#define _POSIX_C_SOURCE 200809L
#include <stdint.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <time.h>

static atomic_int runs;

/* Deliberate host test double. The OHOS build links the real observed Actron fixture. */
int32_t actron_native_smoke_observe(void (*observe)(int32_t)) {
    const int run = atomic_fetch_add(&runs, 1);
    observe(0);
    // Keep the worker active while a real Node Worker environment is terminated.
    if (run == 0 && getenv("ACTRON_HOST_TEARDOWN") != NULL) {
        nanosleep(&(const struct timespec){ .tv_nsec = 500000000 }, NULL);
    }
    if (run == 2) {
        observe(2);
        return 0;
    }
    observe(1);
    observe(2);
    return run == 3 ? 1 : 0;
}
