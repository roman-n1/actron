#include <errno.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <time.h>
#include <stdlib.h>
#include <string.h>
#include "quickjs.h"
#include "actron-js.h"

static unsigned log_count;
static const char *const markers[] = {
    "ACTRON KOS JS RUN 1 Idle -> Loading -> Done; invalid Finish ignored; Finished observed",
    "ACTRON KOS JS RUN 2 Idle -> Loading -> Done; invalid Finish ignored; Finished observed",
    "ACTRON KOS JS STORE Idle -> Loading -> Done; real timer; one Finished; entry stopped",
    "ACTRON KOS JS STORE CANCELED before deadline; no Done or Finished; entry stopped"
};
static JSValue log_message(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    if (argc != 1 || log_count >= sizeof(markers) / sizeof(markers[0]))
        return JS_ThrowTypeError(ctx, "unexpected log message");
    const char *value = JS_ToCString(ctx, argv[0]);
    if (!value) return JS_EXCEPTION;
    int match = strcmp(value, markers[log_count]) == 0;
    if (match) {
        fprintf(stderr, "%s\n", value);
        ++log_count;
    }
    JS_FreeCString(ctx, value);
    return match ? JS_UNDEFINED : JS_ThrowTypeError(ctx, "unexpected Actron output");
}
static int interrupt_after(JSRuntime *rt, void *opaque)
{
    (void)rt;
    int *remaining = opaque;
    return --*remaining <= 0;
}
static void report_exception(JSContext *ctx)
{
    JSValue ex = JS_GetException(ctx);
    const char *s = JS_ToCString(ctx, ex);
    fprintf(stderr, "Actron JS exception: %s\n", s ? s : "(unknown)");
    if (s) JS_FreeCString(ctx, s);
    JS_FreeValue(ctx, ex);
}
enum { TIMER_SLOTS = 64, MAX_CALLBACKS = 4096, MAX_DELAY_MS = 10000 };

static struct {
    int id;
    double due;
    JSValue callback;
} timers[TIMER_SLOTS];
static int next_id;
static int scheduled;
static int canceled;
static int fired;
static int active_timers;

static double monotonic_ms(void)
{
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
    return (double)now.tv_sec * 1000.0 + (double)now.tv_nsec / 1000000.0;
}
static JSValue performance_now(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    (void)argc;
    (void)argv;
    double now = monotonic_ms();
    if (now < 0) return JS_ThrowInternalError(ctx, "monotonic clock failed");
    return JS_NewFloat64(ctx, now);
}
static JSValue set_timeout(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    // The pinned coroutine dispatcher only needs callback + delay.
    if (argc < 1 || argc > 2 || !JS_IsFunction(ctx, argv[0]))
        return JS_ThrowTypeError(ctx, "expected timer callback and delay");
    double delay = 0;
    if (argc == 2 && JS_ToFloat64(ctx, &delay, argv[1]) < 0) return JS_EXCEPTION;
    if (!isfinite(delay) || delay > MAX_DELAY_MS)
        return JS_ThrowRangeError(ctx, "timer delay outside fixture bound");
    if (delay < 0) delay = 0;
    double now = monotonic_ms();
    if (now < 0) return JS_ThrowInternalError(ctx, "monotonic clock failed");
    if (scheduled >= MAX_CALLBACKS)
        return JS_ThrowRangeError(ctx, "timer scheduling budget exhausted");
    for (int i = 0; i < TIMER_SLOTS; ++i) {
        if (timers[i].id) continue;
        timers[i].id = ++next_id;
        timers[i].due = now + delay;
        timers[i].callback = JS_DupValue(ctx, argv[0]);
        ++scheduled;
        ++active_timers;
        return JS_NewInt32(ctx, timers[i].id);
    }
    return JS_ThrowRangeError(ctx, "timer queue is full");
}
static JSValue clear_timeout(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    if (argc == 0) return JS_UNDEFINED;
    int32_t id;
    if (JS_ToInt32(ctx, &id, argv[0]) < 0) return JS_EXCEPTION;
    if (id <= 0) return JS_UNDEFINED;
    for (int i = 0; i < TIMER_SLOTS; ++i) {
        if (timers[i].id != id) continue;
        JS_FreeValue(ctx, timers[i].callback);
        timers[i].id = 0;
        --active_timers;
        ++canceled;
        break;
    }
    return JS_UNDEFINED;
}
static int run_event_loop(JSRuntime *rt, JSContext *ctx)
{
    double started = monotonic_ms();
    const double limit = started + 15000;
    if (started < 0) return -1;
    int callbacks = 0;
    while (JS_IsJobPending(rt) || active_timers) {
        double now = monotonic_ms();
        if (now < 0 || now > limit || ++callbacks > MAX_CALLBACKS) return -1;
        if (JS_IsJobPending(rt)) {
            JSContext *job_ctx = NULL;
            if (JS_ExecutePendingJob(rt, &job_ctx) < 0) {
                report_exception(job_ctx);
                return -1;
            }
            continue;
        }
        // Oldest deadline first, FIFO for ties. Remove the timer before invoking it.
        int next = -1;
        for (int i = 0; i < TIMER_SLOTS; ++i) {
            if (!timers[i].id) continue;
            if (next < 0 || timers[i].due < timers[next].due ||
                (timers[i].due == timers[next].due && timers[i].id < timers[next].id))
                next = i;
        }
        if (next < 0 || timers[next].due > limit) return -1;
        if (timers[next].due > now) {
            double ms = timers[next].due - now;
            struct timespec wait = {
                .tv_sec = (time_t)(ms / 1000),
                .tv_nsec = (long)(fmod(ms, 1000) * 1000000)
            };
            // Round tiny fractional delays up: don't busy-spin at the deadline.
            if (wait.tv_sec == 0 && wait.tv_nsec < 1000000) wait.tv_nsec = 1000000;
            if (nanosleep(&wait, NULL) != 0 && errno != EINTR) return -1;
            continue;
        }
        JSValue callback = timers[next].callback;
        timers[next].id = 0;
        --active_timers;
        ++fired;
        JSValue result = JS_Call(ctx, callback, JS_UNDEFINED, 0, NULL);
        JS_FreeValue(ctx, callback);
        if (JS_IsException(result)) {
            report_exception(ctx);
            return -1;
        }
        JS_FreeValue(ctx, result);
    }
    return scheduled == canceled + fired && active_timers == 0 && fired > 0 && canceled > 0 ? 0 : -1;
}
static void release_timers(JSContext *ctx)
{
    for (int i = 0; i < TIMER_SLOTS; ++i) {
        if (!timers[i].id) continue;
        JS_FreeValue(ctx, timers[i].callback);
        timers[i].id = 0;
    }
}

int main(void)
{
    JSRuntime *rt = JS_NewRuntime();
    if (!rt) return EXIT_FAILURE;
    JS_SetMemoryLimit(rt, 32 * 1024 * 1024);
    JS_SetMaxStackSize(rt, 256 * 1024);
    int remaining = 100000;
    JS_SetInterruptHandler(rt, interrupt_after, &remaining);
    JSContext *ctx = JS_NewContext(rt);
    if (!ctx) { JS_FreeRuntime(rt); return EXIT_FAILURE; }
    int rc = EXIT_FAILURE;
    JSValue global = JS_GetGlobalObject(ctx);
    JSValue console = JS_NewObject(ctx);
    if (JS_SetPropertyStr(ctx, console, "log", JS_NewCFunction(ctx, log_message, "log", 1)) < 0) {
        JS_FreeValue(ctx, console);
        JS_FreeValue(ctx, global);
        goto error;
    }
    int property = JS_SetPropertyStr(ctx, global, "console", console);
    if (property >= 0)
        property = JS_SetPropertyStr(ctx, global, "setTimeout", JS_NewCFunction(ctx, set_timeout, "setTimeout", 2));
    if (property >= 0)
        property = JS_SetPropertyStr(ctx, global, "clearTimeout", JS_NewCFunction(ctx, clear_timeout, "clearTimeout", 1));
    if (property >= 0) {
        JSValue performance = JS_NewObject(ctx);
        property = JS_SetPropertyStr(ctx, performance, "now", JS_NewCFunction(ctx, performance_now, "now", 0));
        if (property < 0) JS_FreeValue(ctx, performance);
        else property = JS_SetPropertyStr(ctx, global, "performance", performance);
    }
    JS_FreeValue(ctx, global);
    if (property < 0) goto error;
    JSValue v = JS_Eval(ctx, actron_js, sizeof(actron_js)-1, "actron-probe.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(v)) goto error;
    JS_FreeValue(ctx, v);
    if (run_event_loop(rt, ctx) != 0 || log_count != sizeof(markers) / sizeof(markers[0])) {
        fprintf(stderr, "Actron JS timer loop/marker failure: scheduled=%d canceled=%d fired=%d active=%d markers=%u\n",
                scheduled, canceled, fired, active_timers, log_count);
        goto done;
    }
    fprintf(stderr, "KOS Actron JS timers drained; canceled=%d fired=%d active=%d\n", canceled, fired, active_timers);
    const char *oversize = "new Uint8Array(64 * 1024 * 1024)";
    v = JS_Eval(ctx, oversize, strlen(oversize), "limit.js", JS_EVAL_TYPE_GLOBAL);
    if (!JS_IsException(v)) { JS_FreeValue(ctx, v); goto done; }
    v = JS_GetException(ctx);
    JS_FreeValue(ctx, v);
    fprintf(stderr, "KOS Actron JS passed, memory limit rejected oversized allocation\n");
    rc = EXIT_SUCCESS;
    goto done;
error:
    report_exception(ctx);
done:
    release_timers(ctx);
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return rc;
}
