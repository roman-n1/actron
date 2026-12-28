#include "ui-bridge.h"
#include "quickjs.h"
#include "actron-ui-js.h"
#include <stdio.h>
#include <stdlib.h>

struct ActronPiUi {
    JSRuntime *runtime;
    JSContext *context;
    JSValue session;
    int remaining;
    int failed;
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

void actron_pi_ui_close(ActronPiUi *ui)
{
    if (!ui) return;
    if (ui->context) {
        JS_FreeValue(ui->context, ui->session);
        JS_FreeContext(ui->context);
    }
    if (ui->runtime) JS_FreeRuntime(ui->runtime);
    free(ui);
}

int actron_pi_ui_open(ActronPiUi **out)
{
    if (!out) return -1;
    *out = NULL;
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
    JSValue result = JS_Eval(ui->context, actron_ui_js, sizeof(actron_ui_js) - 1, "actron-ui.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(result)) goto exception;
    JS_FreeValue(ui->context, result);
    JSValue global = JS_GetGlobalObject(ui->context);
    JSValue factory = JS_GetPropertyStr(ui->context, global, "actronPiUiCreate");
    JS_FreeValue(ui->context, global);
    if (JS_IsException(factory)) goto exception;
    if (!JS_IsFunction(ui->context, factory)) {
        JS_FreeValue(ui->context, factory);
        goto fail;
    }
    ui->session = JS_Call(ui->context, factory, JS_UNDEFINED, 0, NULL);
    JS_FreeValue(ui->context, factory);
    if (JS_IsException(ui->session)) goto exception;
    if (!JS_IsObject(ui->session) || JS_IsJobPending(ui->runtime)) goto fail;
    *out = ui;
    return 0;
exception:
    report_exception(ui);
fail:
    actron_pi_ui_close(ui);
    return -1;
}

static int read_or_dispatch(ActronPiUi *ui, const char *name, ActronUiPhase *phase)
{
    if (!ui || !phase || ui->failed) return -1;
    ui->remaining = 100000;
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
    if (!valid || (code != 0 && code != 1 && code != 2) || JS_IsJobPending(ui->runtime)) {
        ui->failed = 1;
        return -1;
    }
    *phase = (ActronUiPhase)(int)code;
    return 0;
exception:
    report_exception(ui);
    return -1;
}

int actron_pi_ui_phase(ActronPiUi *ui, ActronUiPhase *phase)
{
    return read_or_dispatch(ui, "phase", phase);
}

int actron_pi_ui_send(ActronPiUi *ui, ActronUiAction action, ActronUiPhase *phase)
{
    switch (action) {
        case ACTRON_UI_BEGIN: return read_or_dispatch(ui, "begin", phase);
        case ACTRON_UI_FINISH: return read_or_dispatch(ui, "finish", phase);
        case ACTRON_UI_RESET: return read_or_dispatch(ui, "reset", phase);
        default: return -1;
    }
}
