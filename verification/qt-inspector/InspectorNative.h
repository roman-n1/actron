#ifndef ACTRON_VERIFICATION_INSPECTOR_NATIVE_H
#define ACTRON_VERIFICATION_INSPECTOR_NATIVE_H

#include "InspectorTransport.h"

#ifdef __cplusplus
extern "C" {
#endif

// Verification-only owner-thread handle. Close each successful open once.
// A malformed input returns no handle. A null handle is safe to close.
void *actron_verify_inspector_open(const char *data, int count);
void actron_verify_inspector_close(void *session);
int actron_verify_inspector_dispatch(void *session, int action, const char *id,
    ActronPublishInspector publish, void *context);

#ifdef __cplusplus
}
#endif

#endif
