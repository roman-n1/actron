#include "aurora_actron_bridge.h"

#include <pthread.h>
#include <stdbool.h>
#include <stddef.h>

extern int32_t actron_native_smoke_observe(void (*observe)(int32_t));

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static int32_t queue[4];
static size_t read_index;
static size_t written;
static bool active;
static bool invalid;

static void observe(int32_t phase) {
    pthread_mutex_lock(&lock);
    if (!invalid && written < 3 && phase == (int32_t)written) {
        queue[written++] = phase;
    } else {
        invalid = true;
    }
    pthread_mutex_unlock(&lock);
}

static void *run(void *context) {
    (void)context;
    const int32_t result = actron_native_smoke_observe(observe);
    pthread_mutex_lock(&lock);
    const int32_t terminal = result == 0 && !invalid && written == 3
        ? ACTRON_AURORA_BRIDGE_SUCCEEDED : ACTRON_AURORA_BRIDGE_FAILED;
    queue[written++] = terminal;
    pthread_mutex_unlock(&lock);
    return NULL;
}

int32_t actron_aurora_bridge_start(void) {
    pthread_attr_t attributes;
    pthread_t thread;
    pthread_mutex_lock(&lock);
    if (active) {
        pthread_mutex_unlock(&lock);
        return 1;
    }
    if (pthread_attr_init(&attributes) != 0) {
        pthread_mutex_unlock(&lock);
        return -1;
    }
    active = true;
    invalid = false;
    read_index = 0;
    written = 0;
    const int result = pthread_attr_setdetachstate(&attributes, PTHREAD_CREATE_DETACHED) == 0
        ? pthread_create(&thread, &attributes, run, NULL) : -1;
    (void)pthread_attr_destroy(&attributes);
    if (result != 0) {
        active = false;
    }
    pthread_mutex_unlock(&lock);
    return result == 0 ? 0 : -1;
}

int32_t actron_aurora_bridge_poll(void) {
    pthread_mutex_lock(&lock);
    int32_t update = ACTRON_AURORA_BRIDGE_EMPTY;
    if (read_index < written) {
        update = queue[read_index++];
        if (update == ACTRON_AURORA_BRIDGE_SUCCEEDED || update == ACTRON_AURORA_BRIDGE_FAILED) {
            active = false;
        }
    }
    pthread_mutex_unlock(&lock);
    return update;
}
