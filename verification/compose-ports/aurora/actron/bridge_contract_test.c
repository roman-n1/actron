#define _POSIX_C_SOURCE 200809L
#include "aurora_actron_bridge.h"
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <time.h>

#ifdef ACTRON_BRIDGE_TEST_DOUBLE
static int behavior;

/* Test double for the bridge contract only; platform fixture links actual Actron. */
int32_t actron_native_smoke_observe(void (*observe)(int32_t)) {
    observe(0);
    if (behavior == 1) {
        observe(2);
        return 0;
    }
    observe(1);
    observe(2);
    return behavior == 2 ? -1 : 0;
}

#endif

static int32_t await_update(void) {
    for (int attempt = 0; attempt < 1000; ++attempt) {
        int32_t update = actron_aurora_bridge_poll();
        if (update != ACTRON_AURORA_BRIDGE_EMPTY) {
            return update;
        }
        nanosleep(&(const struct timespec){ .tv_nsec = 1000000 }, NULL);
    }
    assert(!"native worker timed out");
    return ACTRON_AURORA_BRIDGE_EMPTY;
}

static void check_run(int mode, int32_t terminal) {
#ifdef ACTRON_BRIDGE_TEST_DOUBLE
    behavior = mode;
#endif
    assert(actron_aurora_bridge_start() == 0);
    assert(actron_aurora_bridge_start() == 1);
    assert(await_update() == ACTRON_AURORA_BRIDGE_IDLE);
    if (mode != 1) {
        assert(await_update() == ACTRON_AURORA_BRIDGE_LOADING);
        assert(await_update() == ACTRON_AURORA_BRIDGE_DONE);
    }
    assert(await_update() == terminal);
    assert(actron_aurora_bridge_poll() == ACTRON_AURORA_BRIDGE_EMPTY);
}

int main(void) {
    assert(actron_aurora_bridge_poll() == ACTRON_AURORA_BRIDGE_EMPTY);
    check_run(0, ACTRON_AURORA_BRIDGE_SUCCEEDED);
    check_run(0, ACTRON_AURORA_BRIDGE_SUCCEEDED);
#ifdef ACTRON_BRIDGE_TEST_DOUBLE
    check_run(1, ACTRON_AURORA_BRIDGE_FAILED);
    check_run(2, ACTRON_AURORA_BRIDGE_FAILED);
    puts("Aurora C bridge contract with test double: ordered callbacks, duplicate start and failure");
#else
    puts("Aurora shared bridge linked to real Actron: two verified runs");
#endif
}
