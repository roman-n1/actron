#ifndef ACTRON_PI_UI_BRIDGE_H
#define ACTRON_PI_UI_BRIDGE_H

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ActronPiUi ActronPiUi;
typedef enum { ACTRON_UI_IDLE = 0, ACTRON_UI_LOADING = 1, ACTRON_UI_DONE = 2 } ActronUiPhase;
typedef enum { ACTRON_UI_BEGIN = 0, ACTRON_UI_FINISH = 1, ACTRON_UI_RESET = 2 } ActronUiAction;

// Each screen owns one independent runtime and session.
// Return 0 on success; negative status never substitutes a stale phase.
int actron_pi_ui_open(ActronPiUi **out);
// Verification-only deadline selection; normal graphical demo uses 2,000ms.
int actron_pi_ui_open_with_deadline(ActronPiUi **out, int deadline_ms);
int actron_pi_ui_phase(ActronPiUi *ui, ActronUiPhase *phase);
int actron_pi_ui_send(ActronPiUi *ui, ActronUiAction action, ActronUiPhase *phase);
// Explicitly join the Store and drain owned timers before freeing the runtime.
int actron_pi_ui_shutdown(ActronPiUi *ui);
int actron_pi_ui_stats(ActronPiUi *ui, int *events, int *entries, int *timers);
int actron_pi_ui_started_entries(ActronPiUi *ui, int *entries);
void actron_pi_ui_close(ActronPiUi *ui);

#ifdef __cplusplus
}
#endif
#endif
