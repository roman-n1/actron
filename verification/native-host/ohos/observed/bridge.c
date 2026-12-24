#ifdef ACTRON_NODE_HOST_TEST
#include <node_api.h>
#else
#include <napi/native_api.h>
#endif
#include <pthread.h>
#include <stdbool.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>

extern int32_t actron_native_smoke_observe(void (*observe)(int32_t));

enum { IDLE, LOADING, DONE, SUCCEEDED, FAILED };

typedef struct {
    napi_threadsafe_function callback;
    atomic_int references;
    int32_t next;
    bool invalid;
    bool closing;
    bool worker_done;
    bool finalized;
} Run;

/* The fixture's callback has no context argument: admit exactly one worker per module.
 * Keep admission until its terminal event reaches the UI or the UI environment closes. */
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static Run *active;
static int32_t codes[] = { IDLE, LOADING, DONE, SUCCEEDED, FAILED };

static void release_run(Run *run) {
    if (atomic_fetch_sub(&run->references, 1) == 1) free(run);
}

/* Called under lock, via the single worker. Never call ordinary Node-API on this thread. */
static void emit(Run *run, int32_t code) {
    if (run->closing) return;
    const napi_status result = napi_call_threadsafe_function(run->callback, &codes[code], napi_tsfn_nonblocking);
    if (result == napi_closing) run->closing = true;
    if (result != napi_ok) run->invalid = true;
}

static void observe(int32_t phase) {
    pthread_mutex_lock(&lock);
    Run *run = active;
    if (run != NULL && !run->invalid && phase == run->next && phase <= DONE) {
        ++run->next;
        emit(run, phase);
    } else if (run != NULL) {
        run->invalid = true;
    }
    pthread_mutex_unlock(&lock);
}

static void call_ui(napi_env env, napi_value callback, void *context, void *data) {
    Run *run = context;
    const int32_t code = *(const int32_t *)data;
    if (code == SUCCEEDED || code == FAILED) {
        pthread_mutex_lock(&lock);
        if (active == run && run->worker_done) active = NULL;
        pthread_mutex_unlock(&lock);
    }
    /* A closing environment may discard notifications without calling ArkTS. */
    if (env == NULL || callback == NULL) return;
    napi_value value;
    napi_value receiver;
    if (napi_create_int32(env, code, &value) == napi_ok &&
        napi_get_undefined(env, &receiver) == napi_ok) {
        (void)napi_call_function(env, receiver, callback, 1, &value, NULL);
    }
}

static void finalize(napi_env env, void *data, void *hint) {
    (void)env;
    (void)hint;
    Run *run = data;
    pthread_mutex_lock(&lock);
    run->finalized = true;
    run->closing = true;
    if (active == run && run->worker_done) active = NULL;
    pthread_mutex_unlock(&lock);
    release_run(run);
}

static void *execute(void *context) {
    Run *run = context;
    const int32_t result = actron_native_smoke_observe(observe);
    pthread_mutex_lock(&lock);
    run->worker_done = true;
    emit(run, result == 0 && !run->invalid && run->next == 3 ? SUCCEEDED : FAILED);
    if (active == run && run->finalized) active = NULL;
    const bool closing = run->closing;
    pthread_mutex_unlock(&lock);
    /* After napi_closing the worker must not use the thread-safe function again. */
    if (!closing) (void)napi_release_threadsafe_function(run->callback, napi_tsfn_release);
    release_run(run);
    return NULL;
}

static napi_value start_observed(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value callback;
    napi_valuetype type;
    if (napi_get_cb_info(env, info, &argc, &callback, NULL, NULL) != napi_ok ||
        argc != 1 || napi_typeof(env, callback, &type) != napi_ok || type != napi_function) {
        (void)napi_throw_type_error(env, NULL, "Expected a phase callback");
        return NULL;
    }

    pthread_mutex_lock(&lock);
    if (active != NULL) {
        pthread_mutex_unlock(&lock);
        napi_value busy;
        return napi_create_int32(env, 1, &busy) == napi_ok ? busy : NULL;
    }
    Run *run = calloc(1, sizeof(*run));
    napi_value label;
    napi_value started;
    if (run == NULL || napi_create_int32(env, 0, &started) != napi_ok ||
        napi_create_string_utf8(env, "ActronObservedSmoke", NAPI_AUTO_LENGTH, &label) != napi_ok) {
        free(run);
        pthread_mutex_unlock(&lock);
        (void)napi_throw_error(env, NULL, "Could not allocate Actron observation");
        return NULL;
    }
    /* Exactly three phase notifications and one terminal result. No unbounded queue. */
    atomic_init(&run->references, 2);
    if (napi_create_threadsafe_function(env, callback, NULL, label, 4, 1, run, finalize,
                                        run, call_ui, &run->callback) != napi_ok) {
        free(run);
        pthread_mutex_unlock(&lock);
        (void)napi_throw_error(env, NULL, "Could not create Actron observation");
        return NULL;
    }
    pthread_attr_t attributes;
    int result = pthread_attr_init(&attributes);
    if (result == 0) {
        result = pthread_attr_setdetachstate(&attributes, PTHREAD_CREATE_DETACHED);
        if (result == 0) {
            pthread_t thread;
            active = run;
            result = pthread_create(&thread, &attributes, execute, run);
        }
        (void)pthread_attr_destroy(&attributes);
    }
    if (result != 0) {
        active = NULL;
        run->worker_done = true;
        pthread_mutex_unlock(&lock);
        (void)napi_release_threadsafe_function(run->callback, napi_tsfn_abort);
        release_run(run);
        (void)napi_throw_error(env, NULL, "Could not start Actron observation");
        return NULL;
    }
    pthread_mutex_unlock(&lock);
    return started;
}

static napi_value init(napi_env env, napi_value exports) {
    const napi_property_descriptor method = {
        .utf8name = "startObserved",
        .method = start_observed,
        .attributes = napi_default,
    };
    if (napi_define_properties(env, exports, 1, &method) != napi_ok) {
        (void)napi_throw_error(env, NULL, "Could not register Actron observation");
        return NULL;
    }
    return exports;
}

#ifdef ACTRON_NODE_HOST_TEST
NAPI_MODULE(actron_observed, init)
#else
static napi_module module = {
    .nm_version = 1,
    .nm_register_func = init,
    .nm_modname = "actron_observed_napi",
};

__attribute__((constructor))
static void register_module(void) {
    napi_module_register(&module);
}
#endif
