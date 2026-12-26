#include "InspectorNative.h"

#include <assert.h>
#include <stddef.h>
#include <string.h>

static int opened, closed, dispatched, published;
static int marker;
static void *expected_context;

// A narrow test double for the checked Kotlin exports. Assert every pointer
// that enters Kotlin is valid; no recording or selection logic lives here.
int actron_inspector_open_checked(const char *data, int count, void **result) {
    assert(data && result);
    ++opened;
    if (count < 1 || count > 8 * 1024 * 1024 || *data == '!') return 1;
    *result = &marker;
    return 0;
}
void actron_inspector_close_checked(void *handle) {
    assert(handle == &marker);
    ++closed;
}
int actron_inspector_dispatch_checked(void *handle, int action, const char *id,
    ActronPublishInspector publish, void *context) {
    assert(handle == &marker && id && publish && context);
    ++dispatched;
    if (action < ActronSelectFrame || action > ActronPreviewSelected) return 1;
    if (action == ActronSelectFrame) assert(strcmp(id, "5") == 0);
    else assert(*id == '\0');
    publish(context, "5", "5", "{}");
    return 0;
}
static void observe(void *context, const char *selected, const char *preview, const char *snapshot) {
    assert(context == expected_context);
    assert(strcmp(selected, "5") == 0 && strcmp(preview, "5") == 0 && strcmp(snapshot, "{}") == 0);
    ++published;
}
int main(void) {
    assert(!actron_verify_inspector_open(NULL, 1));
    assert(!actron_verify_inspector_open("x", 0));
    assert(!actron_verify_inspector_open("x", 8 * 1024 * 1024 + 1));
    assert(opened == 2);
    assert(!actron_verify_inspector_open("!", 1));
    assert(opened == 3);
    void *session = actron_verify_inspector_open("x", 1);
    assert(session == &marker && opened == 4);
    actron_verify_inspector_close(NULL);
    assert(closed == 0);
    assert(actron_verify_inspector_dispatch(NULL, ActronSelectFrame, "5", observe, NULL));
    assert(actron_verify_inspector_dispatch(session, ActronSelectFrame, NULL, observe, NULL));
    assert(actron_verify_inspector_dispatch(session, ActronSelectFrame, "5", NULL, NULL));
    assert(actron_verify_inspector_dispatch(session, 99, "5", observe, NULL));
    assert(dispatched == 1 && published == 0);
    assert(!actron_verify_inspector_dispatch(session, ActronReturnToLive, NULL, observe, NULL));
    expected_context = &marker;
    assert(!actron_verify_inspector_dispatch(session, ActronSelectFrame, "5", observe, &marker));
    assert(dispatched == 3 && published == 2);
    actron_verify_inspector_close(session);
    assert(closed == 1);
    return 0;
}
