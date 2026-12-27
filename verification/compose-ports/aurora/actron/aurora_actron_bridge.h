#ifndef AURORA_ACTRON_BRIDGE_H
#define AURORA_ACTRON_BRIDGE_H

#include <stdint.h>

enum {
    ACTRON_AURORA_BRIDGE_IDLE = 0,
    ACTRON_AURORA_BRIDGE_LOADING = 1,
    ACTRON_AURORA_BRIDGE_DONE = 2,
    ACTRON_AURORA_BRIDGE_SUCCEEDED = 3,
    ACTRON_AURORA_BRIDGE_FAILED = 4,
    ACTRON_AURORA_BRIDGE_EMPTY = -1,
};

/* Returns 0 (started), 1 (already in flight), or -1 (cannot start). */
int32_t actron_aurora_bridge_start(void);
/* A terminal result releases the bridge for the next run. Poll on the UI owner. */
int32_t actron_aurora_bridge_poll(void);

#endif
