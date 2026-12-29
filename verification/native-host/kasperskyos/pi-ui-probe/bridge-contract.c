#include "ui-bridge.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

#define CHECK(condition) do { if (!(condition)) { fprintf(stderr, "contract failed: %s\n", #condition); goto failed; } } while (0)
#define PHASE(ui, expected) CHECK(actron_pi_ui_phase(ui, &phase) == 0 && phase == expected)
#define SEND(ui, action) CHECK(actron_pi_ui_send(ui, action, &phase) == 0)

static double now_ms(void)
{
    struct timespec time;
    if (clock_gettime(CLOCK_MONOTONIC, &time) != 0) return -1;
    return (double)time.tv_sec * 1000.0 + (double)time.tv_nsec / 1000000.0;
}

static int pause_ms(long ms)
{
    struct timespec pause = { .tv_sec = ms / 1000, .tv_nsec = (ms % 1000) * 1000000 };
    while (nanosleep(&pause, &pause) != 0) if (errno != EINTR) return -1;
    return 0;
}

static int await(ActronPiUi *ui, ActronUiPhase expected, int events, int entries)
{
    double start = now_ms();
    if (start < 0) return -1;
    for (;;) {
        ActronUiPhase phase;
        int e, active, timers;
        if (actron_pi_ui_phase(ui, &phase) != 0 || actron_pi_ui_stats(ui, &e, &active, &timers) != 0) {
            fprintf(stderr, "Store observation API failed\n");
            return -1;
        }
        if (phase == expected && e == events && active == entries) return 0;
        double now = now_ms();
        if (now < 0 || now - start > 20000 || pause_ms(5) != 0) {
            fprintf(stderr, "Store wait: expected phase=%d events=%d entries=%d; observed phase=%d events=%d entries=%d timers=%d elapsed=%.1fms\n",
                    (int)expected, events, entries, (int)phase, e, active, timers, now - start);
            return -1;
        }
    }
}

int main(void)
{
    ActronPiUi *a = NULL, *b = NULL;
    ActronUiPhase phase;
    int events, entries, timers, started_entries;
    CHECK(actron_pi_ui_open(&a) == 0);
    CHECK(actron_pi_ui_open_with_deadline(&b, 15000) == 0);
    PHASE(a, ACTRON_UI_IDLE);
    SEND(a, ACTRON_UI_FINISH);
    PHASE(a, ACTRON_UI_IDLE);
    double started = now_ms();
    CHECK(started >= 0);
    SEND(a, ACTRON_UI_BEGIN);
    fprintf(stderr, "Begin returned phase=%d at %.1fms\n", (int)phase, now_ms() - started);
    // A slow renderer may miss a short-lived Loading snapshot. Prove the
    // real entry ran once and stopped; the final event and minimum elapsed
    // time establish the actual Store transition without a polling race.
    PHASE(b, ACTRON_UI_IDLE);
    CHECK(await(a, ACTRON_UI_DONE, 1, 0) == 0);
    CHECK(now_ms() - started >= 2000);
    CHECK(actron_pi_ui_started_entries(a, &started_entries) == 0 && started_entries == 1);
    fprintf(stderr, "ACTRON KOS PI C Store: real timer and one event\n");
    // Use a separate longer real deadline for cancellation. Prove we act
    // while Loading and after the owned entry has begun on slow QEMU.
    SEND(b, ACTRON_UI_BEGIN);
    CHECK(await(b, ACTRON_UI_LOADING, 0, 1) == 0);
    SEND(b, ACTRON_UI_BEGIN);
    CHECK(await(b, ACTRON_UI_LOADING, 0, 1) == 0);
    CHECK(actron_pi_ui_started_entries(b, &started_entries) == 0 && started_entries == 1);
    SEND(b, ACTRON_UI_RESET);
    CHECK(await(b, ACTRON_UI_IDLE, 0, 0) == 0);
    CHECK(pause_ms(15100) == 0);
    PHASE(b, ACTRON_UI_IDLE);
    CHECK(actron_pi_ui_stats(b, &events, &entries, &timers) == 0);
    CHECK(events == 0 && entries == 0 && timers == 0);
    fprintf(stderr, "ACTRON KOS PI C Store: reset cancels owned timer\n");
    CHECK(actron_pi_ui_send(b, (ActronUiAction)99, &phase) != 0);
    PHASE(b, ACTRON_UI_IDLE);
    SEND(b, ACTRON_UI_BEGIN);
    CHECK(await(b, ACTRON_UI_LOADING, 0, 1) == 0);
    CHECK(actron_pi_ui_started_entries(b, &started_entries) == 0 && started_entries == 2);
    CHECK(actron_pi_ui_shutdown(b) == 0);
    CHECK(pause_ms(15100) == 0);
    PHASE(b, ACTRON_UI_LOADING);
    CHECK(actron_pi_ui_stats(b, &events, &entries, &timers) == 0);
    CHECK(events == 0 && entries == 0 && timers == 0);
    CHECK(actron_pi_ui_send(b, ACTRON_UI_BEGIN, &phase) != 0);
    PHASE(a, ACTRON_UI_DONE);
    CHECK(actron_pi_ui_shutdown(a) == 0 && actron_pi_ui_shutdown(b) == 0);
    actron_pi_ui_close(a);
    actron_pi_ui_close(b);
    fprintf(stderr, "ACTRON KOS PI C Store: close drains owned work; independent sessions passed\n");
    return EXIT_SUCCESS;
failed:
    actron_pi_ui_close(a);
    actron_pi_ui_close(b);
    return EXIT_FAILURE;
}
