#include <napi/native_api.h>
#include <stdint.h>
#include <stdlib.h>

extern int32_t actron_native_smoke(void);

typedef struct {
    napi_deferred completion;
    napi_async_work work;
    int32_t result;
} Smoke;

static void execute_smoke(napi_env env, void *data) {
    (void)env;
    Smoke *smoke = data;
    smoke->result = actron_native_smoke();
}

static void complete_smoke(napi_env env, napi_status status, void *data) {
    Smoke *smoke = data;
    napi_value passed;
    if (env != NULL) {
        if (napi_get_boolean(env, status == napi_ok && smoke->result == 0, &passed) == napi_ok) {
            (void)napi_resolve_deferred(env, smoke->completion, passed);
        }
        (void)napi_delete_async_work(env, smoke->work);
    }
    free(smoke);
}

static napi_value run_smoke(napi_env env, napi_callback_info info) {
    (void)info;
    Smoke *smoke = calloc(1, sizeof(*smoke));
    if (smoke == NULL) {
        (void)napi_throw_error(env, NULL, "Could not allocate the Actron smoke test");
        return NULL;
    }

    napi_value promise;
    napi_value label;
    if (napi_create_string_utf8(env, "ActronNativeSmoke", NAPI_AUTO_LENGTH, &label) != napi_ok ||
        napi_create_promise(env, &smoke->completion, &promise) != napi_ok ||
        napi_create_async_work(env, NULL, label, execute_smoke, complete_smoke, smoke, &smoke->work) != napi_ok) {
        free(smoke);
        (void)napi_throw_error(env, NULL, "Could not create the Actron smoke test");
        return NULL;
    }

    if (napi_queue_async_work(env, smoke->work) != napi_ok) {
        (void)napi_delete_async_work(env, smoke->work);
        free(smoke);
        (void)napi_throw_error(env, NULL, "Could not start the Actron smoke test");
        return NULL;
    }
    return promise;
}

static napi_value init(napi_env env, napi_value exports) {
    const napi_property_descriptor method = {
        .utf8name = "runSmoke",
        .method = run_smoke,
        .attributes = napi_default,
    };
    if (napi_define_properties(env, exports, 1, &method) != napi_ok) {
        (void)napi_throw_error(env, NULL, "Could not register the Actron smoke test");
        return NULL;
    }
    return exports;
}

static napi_module module = {
    .nm_version = 1,
    .nm_register_func = init,
    .nm_modname = "actron_smoke_napi",
};

__attribute__((constructor))
static void register_module(void) {
    napi_module_register(&module);
}
