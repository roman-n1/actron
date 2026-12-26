package actron.statechart.machine

/**
 * Result eligibility belongs to the committed snapshot, not to the executor's later
 * cancellation message. Registering Latest revokes older owners of the same lane at
 * the decision boundary. Other lanes and queued policies retain their existing owners.
 */
internal fun commandsOwnedAfterCommit(
    previous: Map<CommandId, CommandRecord>,
    exited: Set<ActivationId>,
    registrations: List<CommandRegistration<*>>,
): Map<CommandId, CommandRecord> =
    buildMap {
        putAll(previous.filterValues { it.scope !in exited })
        for (registration in registrations) {
            if (registration.policy == ConcurrencyPolicy.Latest) {
                entries.removeAll { it.value.lane == registration.lane }
            }
            put(registration.id, CommandRecord(registration.scope, registration.lane))
        }
    }
