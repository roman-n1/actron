#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "quickjs.h"
#include "actron-js.h"

static unsigned log_count;
static const char *const markers[] = {
    "ACTRON KOS JS RUN 1 Idle -> Loading -> Done; invalid Finish ignored; Finished observed",
    "ACTRON KOS JS RUN 2 Idle -> Loading -> Done; invalid Finish ignored; Finished observed"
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
    JS_FreeValue(ctx, global);
    if (property < 0) goto error;
    JSValue v = JS_Eval(ctx, actron_js, sizeof(actron_js)-1, "actron-probe.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(v)) goto error;
    JS_FreeValue(ctx, v);
    JSContext *job_ctx = NULL;
    int jobs = 0;
    while (JS_IsJobPending(rt)) {
        if (++jobs > 100) goto done;
        if (JS_ExecutePendingJob(rt, &job_ctx) < 0) { report_exception(job_ctx); goto done; }
    }
    if (log_count != 2) goto done;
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
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return rc;
}
