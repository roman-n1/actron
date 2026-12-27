#ifndef ACTRON_VERIFICATION_INSPECTOR_TRANSPORT_H
#define ACTRON_VERIFICATION_INSPECTOR_TRANSPORT_H

#ifdef __cplusplus
extern "C" {
#endif

typedef enum ActronInspectorAction {
    ActronSelectFrame = 0,
    ActronReturnToLive = 1,
    ActronPreviewSelected = 2,
} ActronInspectorAction;

// Callback only during dispatch, on the same thread. All strings are non-null,
// NUL-terminated UTF-8 and borrowed for the duration of the callback.
// IDs are canonical positive decimal values. Empty means no frame.
typedef void (*ActronPublishInspector)(void *context, const char *selected_id,
    const char *preview_id, const char *preview_json);

// On success return zero and publish exactly one complete projection.
// On failure return nonzero without publishing.
typedef int (*ActronDispatchInspector)(void *session, ActronInspectorAction action,
    const char *frame_id, ActronPublishInspector publish, void *publish_context);

#ifdef __cplusplus
}
#endif

#endif
