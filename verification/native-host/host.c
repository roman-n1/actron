#include <stdint.h>
#include <stdio.h>

extern int32_t actron_native_smoke(void);

int main(void) {
    const int32_t result = actron_native_smoke();
    if (result != 0) {
        return 1;
    }
    puts("Actron native host: state, event, cancellation and close OK");
    return 0;
}
