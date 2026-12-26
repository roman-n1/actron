#include "InspectorNative.h"

#include <stddef.h>

// The C entry point normalizes optional ABI inputs. Kotlin owns the recording
// bounds, session and selection; all pointers crossing into it are non-null.
extern int actron_inspector_open_checked(const char *data, int count, void **result);
extern void actron_inspector_close_checked(void *handle);
extern int actron_inspector_dispatch_checked(void *handle, int action, const char *id,
    ActronPublishInspector publish, void *context);

void *actron_verify_inspector_open(const char *data, int count) {
    if (!data) return NULL;
    void *result = NULL;
    return actron_inspector_open_checked(data, count, &result) == 0 ? result : NULL;
}

void actron_verify_inspector_close(void *session) {
    if (session) actron_inspector_close_checked(session);
}

struct callback_context {
    ActronPublishInspector publish;
    void *context;
};

static void forward_projection(void *context, const char *selected,
    const char *preview, const char *snapshot) {
    const struct callback_context *callback = context;
    callback->publish(callback->context, selected, preview, snapshot);
}

int actron_verify_inspector_dispatch(void *session, int action, const char *id,
    ActronPublishInspector publish, void *context) {
    if (!session || !publish || (action == ActronSelectFrame && !id)) return 1;
    struct callback_context callback = { publish, context };
    return actron_inspector_dispatch_checked(session, action, id ? id : "",
        forward_projection, &callback);
}
