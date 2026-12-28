#include "ui-bridge.h"
#include <stdio.h>
#include <stdlib.h>

#define CHECK(condition) do { if (!(condition)) { fprintf(stderr, "contract failed: %s\n", #condition); goto failed; } } while (0)
#define PHASE(ui, expected) CHECK(actron_pi_ui_phase(ui, &phase) == 0 && phase == expected)
#define SEND(ui, action, expected) CHECK(actron_pi_ui_send(ui, action, &phase) == 0 && phase == expected)

int main(void)
{
    ActronPiUi *a = NULL, *b = NULL;
    ActronUiPhase phase;
    CHECK(actron_pi_ui_open(&a) == 0);
    CHECK(actron_pi_ui_open(&b) == 0);
    PHASE(a, ACTRON_UI_IDLE);
    SEND(a, ACTRON_UI_FINISH, ACTRON_UI_IDLE);
    SEND(a, ACTRON_UI_BEGIN, ACTRON_UI_LOADING);
    SEND(a, ACTRON_UI_BEGIN, ACTRON_UI_LOADING);
    SEND(a, ACTRON_UI_FINISH, ACTRON_UI_DONE);
    SEND(a, ACTRON_UI_FINISH, ACTRON_UI_DONE);
    SEND(a, ACTRON_UI_RESET, ACTRON_UI_IDLE);
    SEND(a, ACTRON_UI_BEGIN, ACTRON_UI_LOADING);
    SEND(a, ACTRON_UI_RESET, ACTRON_UI_IDLE);
    SEND(a, ACTRON_UI_FINISH, ACTRON_UI_IDLE);
    PHASE(b, ACTRON_UI_IDLE);
    SEND(b, ACTRON_UI_BEGIN, ACTRON_UI_LOADING);
    PHASE(a, ACTRON_UI_IDLE);
    CHECK(actron_pi_ui_send(a, (ActronUiAction)99, &phase) != 0);
    PHASE(a, ACTRON_UI_IDLE);
    actron_pi_ui_close(a);
    actron_pi_ui_close(b);
    puts("ACTRON KOS PI UI C bridge: all contract transitions and isolation passed");
    return EXIT_SUCCESS;
failed:
    actron_pi_ui_close(a);
    actron_pi_ui_close(b);
    return EXIT_FAILURE;
}
