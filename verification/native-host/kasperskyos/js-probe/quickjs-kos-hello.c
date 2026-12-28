#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "quickjs.h"

static int interrupt_after(JSRuntime *rt, void *opaque)
{
    (void)rt;
    int *remaining = opaque;
    return --*remaining <= 0;
}

int main(void)
{
    JSRuntime *rt = JS_NewRuntime();
    if (!rt) return EXIT_FAILURE;
    JS_SetMemoryLimit(rt, 8 * 1024 * 1024);
    JS_SetMaxStackSize(rt, 128 * 1024);
    int remaining = 100000;
    JS_SetInterruptHandler(rt, interrupt_after, &remaining);
    JSContext *ctx = JS_NewContext(rt);
    if (!ctx) { JS_FreeRuntime(rt); return EXIT_FAILURE; }
    int rc = EXIT_FAILURE;
    const char *code = "globalThis.probe = 0; Promise.resolve(21).then(x => globalThis.probe = x * 2);";
    JSValue v = JS_Eval(ctx, code, strlen(code), "probe.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(v)) goto done;
    JS_FreeValue(ctx, v);
    JSContext *job_ctx = NULL;
    int jobs = 0;
    while (JS_IsJobPending(rt)) {
        if (++jobs > 100 || JS_ExecutePendingJob(rt, &job_ctx) < 0) goto end;
    }
    const char *check = "globalThis.probe";
    v = JS_Eval(ctx, check, strlen(check), "check.js", JS_EVAL_TYPE_GLOBAL);
    int result = 0;
    if (JS_IsException(v) || JS_ToInt32(ctx, &result, v) < 0 || result != 42) goto done;
    JS_FreeValue(ctx, v);
    fprintf(stderr, "KOS QuickJS Promise result: %d\n", result);
    const char *oversize = "new Uint8Array(32 * 1024 * 1024)";
    v = JS_Eval(ctx, oversize, strlen(oversize), "limit.js", JS_EVAL_TYPE_GLOBAL);
    if (!JS_IsException(v)) goto done;
    JS_FreeValue(ctx, v);
    v = JS_GetException(ctx);
    JS_FreeValue(ctx, v);
    fprintf(stderr, "KOS QuickJS memory limit rejected oversized allocation\n");
    rc = EXIT_SUCCESS;
    goto end;
done:
    JS_FreeValue(ctx, v);
end:
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return rc;
}
