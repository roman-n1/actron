#include <stddef.h>
#include <stdint.h>
#include <stdio.h>

extern int32_t actron_native_smoke(void);
extern int32_t actron_native_smoke_observe(void (*observe)(int32_t phase));

static int32_t phases[3];
static size_t observed_count;

static void observe_phase(int32_t phase) {
    if (observed_count < sizeof phases / sizeof phases[0]) {
        phases[observed_count] = phase;
    }
    observed_count++;
}

static int phases_match(void) {
    return observed_count == 3 && phases[0] == 0 && phases[1] == 1 && phases[2] == 2;
}

int main(void) {
    if (actron_native_smoke() != 0) {
        return 1;
    }
    for (int run = 0; run < 2; run++) {
        observed_count = 0;
        if (actron_native_smoke_observe(observe_phase) != 0 || !phases_match()) {
            fputs("Actron native host: incorrect observed phase sequence\n", stderr);
            return 1;
        }
    }
    puts("Actron native host: observed Idle, Loading and Done in two separate runs");
    puts("Actron native host: state, event, cancellation and close OK");
    return 0;
}
