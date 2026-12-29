#include "ui-bridge.h"
#include "quickjs.h"
#include "actron-ui-js.h"
#include <errno.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <time.h>
#include <stdlib.h>

enum { TIMER_SLOTS = 64, MAX_PUMP_STEPS = 256, MAX_DELAY_MS = 30000 };

struct UiTimer {
    int32_t id;
    double due;
    JSValue callback;
};

struct ActronPiUi {
    JSRuntime *runtime;
    JSContext *context;
    JSValue session;
    int remaining;
    int failed;
    int joined;
    int32_t next_id;
    struct UiTimer timers[TIMER_SLOTS];
};

static int bounded(JSRuntime *runtime, void *opaque)
{
    (void)runtime;
    ActronPiUi *ui = opaque;
    return --ui->remaining <= 0;
}

static void report_exception(ActronPiUi *ui)
{
    JSValue exception = JS_GetException(ui->context);
    const char *description = JS_ToCString(ui->context, exception);
    fprintf(stderr, "Actron Pi UI JS error: %s\n", description ? description : "(unknown)");
    if (description) JS_FreeCString(ui->context, description);
    JS_FreeValue(ui->context, exception);
    ui->failed = 1;
}

static double monotonic_ms(void)
{
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1;
    return (double)now.tv_sec * 1000.0 + (double)now.tv_nsec / 1000000.0;
}

static JSValue performance_now(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self; (void)argc; (void)argv;
    double now = monotonic_ms();
    return now < 0 ? JS_ThrowInternalError(ctx, "monotonic clock failed") : JS_NewFloat64(ctx, now);
}

static JSValue set_timeout(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    ActronPiUi *ui = JS_GetContextOpaque(ctx);
    if (argc < 1 || argc > 2 || !JS_IsFunction(ctx, argv[0]))
        return JS_ThrowTypeError(ctx, "expected callback and delay");
    double delay = 0;
    if (argc == 2 && JS_ToFloat64(ctx, &delay, argv[1]) < 0) return JS_EXCEPTION;
    if (!isfinite(delay) || delay > MAX_DELAY_MS || ui->next_id == INT32_MAX)
        return JS_ThrowRangeError(ctx, "timer bound exceeded");
    if (delay < 0) delay = 0;
    double now = monotonic_ms();
    if (now < 0) return JS_ThrowInternalError(ctx, "monotonic clock failed");
    for (int i = 0; i < TIMER_SLOTS; ++i) {
        if (ui->timers[i].id) continue;
        ui->timers[i].id = ++ui->next_id;
        ui->timers[i].due = now + delay;
        ui->timers[i].callback = JS_DupValue(ctx, argv[0]);
        return JS_NewInt32(ctx, ui->timers[i].id);
    }
    return JS_ThrowRangeError(ctx, "timer queue full");
}

static JSValue clear_timeout(JSContext *ctx, JSValueConst self, int argc, JSValueConst *argv)
{
    (void)self;
    ActronPiUi *ui = JS_GetContextOpaque(ctx);
    int32_t id;
    if (argc < 1) return JS_UNDEFINED;
    if (JS_ToInt32(ctx, &id, argv[0]) < 0) return JS_EXCEPTION;
    if (id <= 0) return JS_UNDEFINED;
    for (int i = 0; i < TIMER_SLOTS; ++i) {
        if (ui->timers[i].id != id) continue;
        JS_FreeValue(ctx, ui->timers[i].callback);
        ui->timers[i].id = 0;
        break;
    }
    return JS_UNDEFINED;
}

static int active_timers(const ActronPiUi *ui)
{
    int count = 0;
    for (int i = 0; i < TIMER_SLOTS; ++i) if (ui->timers[i].id) ++count;
    return count;
}

// Pump only work due now, never sleep inside a frame or run a callback on a
// different thread. Each independent runtime owns all its timer handles.
static int pump(ActronPiUi *ui)
{
    if (!ui || ui->failed) return -1;
    for (int steps = 0; steps < MAX_PUMP_STEPS; ++steps) {
        if (JS_IsJobPending(ui->runtime)) {
            JSContext *job_ctx = NULL;
            if (JS_ExecutePendingJob(ui->runtime, &job_ctx) < 0) goto exception;
            continue;
        }
        double now = monotonic_ms();
        if (now < 0) break;
        int next = -1;
        for (int i = 0; i < TIMER_SLOTS; ++i) {
            struct UiTimer *timer = &ui->timers[i];
            if (!timer->id || timer->due > now) continue;
            if (next < 0 || timer->due < ui->timers[next].due ||
                (timer->due == ui->timers[next].due && timer->id < ui->timers[next].id)) next = i;
        }
        if (next < 0) return 0;
        JSValue callback = ui->timers[next].callback;
        ui->timers[next].id = 0;
        JSValue result = JS_Call(ui->context, callback, JS_UNDEFINED, 0, NULL);
        JS_FreeValue(ui->context, callback);
        if (JS_IsException(result)) goto exception;
        JS_FreeValue(ui->context, result);
    }
    fprintf(stderr, "Actron Pi UI pump budget exceeded or clock failed\n");
    ui->failed = 1;
    return -1;
exception:
    report_exception(ui);
    return -1;
}

static int install_timers(ActronPiUi *ui)
{
    JSContext *ctx = ui->context;
    JS_SetContextOpaque(ctx, ui);
    JSValue global = JS_GetGlobalObject(ctx);
    int rc = JS_SetPropertyStr(ctx, global, "setTimeout", JS_NewCFunction(ctx, set_timeout, "setTimeout", 2));
    if (rc >= 0) rc = JS_SetPropertyStr(ctx, global, "clearTimeout", JS_NewCFunction(ctx, clear_timeout, "clearTimeout", 1));
    if (rc >= 0) {
        JSValue performance = JS_NewObject(ctx);
        rc = JS_SetPropertyStr(ctx, performance, "now", JS_NewCFunction(ctx, performance_now, "now", 0));
        if (rc < 0) JS_FreeValue(ctx, performance);
        else rc = JS_SetPropertyStr(ctx, global, "performance", performance);
    }
    JS_FreeValue(ctx, global);
    return rc;
}

void actron_pi_ui_close(ActronPiUi *ui)
{
    if (!ui) return;
    if (ui->context) {
        if (!ui->failed && JS_IsObject(ui->session) && !ui->joined) (void)actron_pi_ui_shutdown(ui);
        for (int i = 0; i < TIMER_SLOTS; ++i)
            if (ui->timers[i].id) JS_FreeValue(ui->context, ui->timers[i].callback);
        JS_FreeValue(ui->context, ui->session);
        JS_FreeContext(ui->context);
    }
    if (ui->runtime) JS_FreeRuntime(ui->runtime);
    free(ui);
}

int actron_pi_ui_open(ActronPiUi **out)
{
    return actron_pi_ui_open_with_deadline(out, 2000);
}

int actron_pi_ui_open_with_deadline(ActronPiUi **out, int deadline_ms)
{
    if (!out) return -1;
    *out = NULL;
    if (deadline_ms < 1 || deadline_ms > MAX_DELAY_MS) return -1;
    ActronPiUi *ui = calloc(1, sizeof(*ui));
    if (!ui) return -1;
    ui->session = JS_UNDEFINED;
    ui->runtime = JS_NewRuntime();
    if (!ui->runtime) goto fail;
    JS_SetMemoryLimit(ui->runtime, 32 * 1024 * 1024);
    JS_SetMaxStackSize(ui->runtime, 256 * 1024);
    ui->remaining = 100000;
    JS_SetInterruptHandler(ui->runtime, bounded, ui);
    ui->context = JS_NewContext(ui->runtime);
    if (!ui->context) goto fail;
    if (install_timers(ui) < 0) goto exception;
    JSValue result = JS_Eval(ui->context, actron_ui_js, sizeof(actron_ui_js) - 1, "actron-ui.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(result)) goto exception;
    JS_FreeValue(ui->context, result);
    JSValue global = JS_GetGlobalObject(ui->context);
    JSValue factory = JS_GetPropertyStr(ui->context, global, "actronPiAsyncCreate");
    JS_FreeValue(ui->context, global);
    if (JS_IsException(factory)) goto exception;
    if (!JS_IsFunction(ui->context, factory)) {
        JS_FreeValue(ui->context, factory);
        goto fail;
    }
    JSValue deadline = JS_NewInt32(ui->context, deadline_ms);
    ui->session = JS_Call(ui->context, factory, JS_UNDEFINED, 1, &deadline);
    JS_FreeValue(ui->context, deadline);
    JS_FreeValue(ui->context, factory);
    if (JS_IsException(ui->session)) goto exception;
    if (!JS_IsObject(ui->session) || pump(ui) != 0) goto fail;
    *out = ui;
    return 0;
exception:
    report_exception(ui);
fail:
    actron_pi_ui_close(ui);
    return -1;
}

static int call_int(ActronPiUi *ui, const char *name, int *out)
{
    if (!ui || !out || ui->failed) return -1;
    ui->remaining = 100000;
    if (pump(ui) != 0) return -1;
    JSValue function = JS_GetPropertyStr(ui->context, ui->session, name);
    if (JS_IsException(function)) goto exception;
    if (!JS_IsFunction(ui->context, function)) {
        JS_FreeValue(ui->context, function);
        ui->failed = 1;
        return -1;
    }
    JSValue result = JS_Call(ui->context, function, ui->session, 0, NULL);
    JS_FreeValue(ui->context, function);
    if (JS_IsException(result)) goto exception;
    double code = -1;
    int valid = JS_IsNumber(result) && JS_ToFloat64(ui->context, &code, result) == 0;
    JS_FreeValue(ui->context, result);
    if (!valid || !isfinite(code) || code < 0 || code > INT32_MAX || code != (double)(int32_t)code) {
        ui->failed = 1;
        return -1;
    }
    *out = (int)code;
    return pump(ui);
exception:
    report_exception(ui);
    return -1;
}

static int read_phase(ActronPiUi *ui, const char *name, ActronUiPhase *phase)
{
    int code;
    if (!phase || call_int(ui, name, &code) != 0 || code > 2) return -1;
    *phase = (ActronUiPhase)code;
    return 0;
}

int actron_pi_ui_phase(ActronPiUi *ui, ActronUiPhase *phase)
{
    return read_phase(ui, "phase", phase);
}

int actron_pi_ui_stats(ActronPiUi *ui, int *events, int *entries, int *timers)
{
    if (!events || !entries || !timers || call_int(ui, "eventCount", events) != 0 ||
        call_int(ui, "activeEntries", entries) != 0) return -1;
    *timers = active_timers(ui);
    return 0;
}

int actron_pi_ui_started_entries(ActronPiUi *ui, int *entries)
{
    return call_int(ui, "startedEntries", entries);
}

int actron_pi_ui_shutdown(ActronPiUi *ui)
{
    if (!ui || ui->failed) return -1;
    if (ui->joined) return 0;
    const double start = monotonic_ms();
    if (start < 0) return -1;
    for (;;) {
        int joined;
        if (call_int(ui, "close", &joined) != 0) return -1;
        if (joined == 1 && !JS_IsJobPending(ui->runtime) && !active_timers(ui)) {
            ui->joined = 1;
            return 0;
        }
        double now = monotonic_ms();
        if (now < 0 || now - start > 2000) break;
        const struct timespec pause = { .tv_sec = 0, .tv_nsec = 1000000 };
        if (nanosleep(&pause, NULL) != 0 && errno != EINTR) break;
    }
    ui->failed = 1;
    return -1;
}

int actron_pi_ui_send(ActronPiUi *ui, ActronUiAction action, ActronUiPhase *phase)
{
    if (!ui || ui->joined) return -1;
    switch (action) {
        case ACTRON_UI_BEGIN: return read_phase(ui, "begin", phase);
        case ACTRON_UI_FINISH: return read_phase(ui, "finish", phase);
        case ACTRON_UI_RESET: return read_phase(ui, "reset", phase);
        default: return -1;
    }
}
