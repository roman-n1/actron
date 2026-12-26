#ifndef ACTRON_COMPOSE_SMOKE_H
#define ACTRON_COMPOSE_SMOKE_H

/* Callback is synchronous and reports the observed Idle, Loading and Done phases. */
int actron_native_smoke_observe(void (*observe)(int));

#endif
