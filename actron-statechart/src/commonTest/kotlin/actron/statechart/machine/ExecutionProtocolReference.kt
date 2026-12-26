package actron.statechart.machine

/**
 * Independent, finite reference protocol for one state-owned request and one retained-effect
 * collector. The alphabet permits two request identities and two collector lifetimes. No
 * wall clock or implementation internals occur in the model. Every reachable edge within
 * those bounds can be explored, including late outputs delivered after cancellation or close.
 */
internal object ExecutionProtocolReference {
    sealed interface Owner {
        data object Idle : Owner

        data class Running(
            val id: Int,
        ) : Owner

        data class Completed(
            val id: Int,
        ) : Owner
    }

    sealed interface Collector {
        data object Absent : Collector

        data object Awaiting : Collector

        data class Handling(
            val id: Int,
        ) : Collector
    }

    data class Effect(
        val id: Int,
        val attempts: Int = 0,
    )

    data class State(
        val issued: Int = 0,
        val owner: Owner = Owner.Idle,
        val value: Int = 0,
        val revision: Long = 1,
        val effects: List<Effect> = emptyList(),
        val subscriptions: Int = 0,
        val collector: Collector = Collector.Absent,
        val closed: Boolean = false,
    )

    sealed interface Input {
        data object Request : Input

        data object Cancel : Input

        data class Result(
            val id: Int,
        ) : Input

        data class Complete(
            val id: Int,
        ) : Input

        data object Subscribe : Input

        data object Unsubscribe : Input

        data class Acknowledge(
            val id: Int,
        ) : Input

        data object Close : Input
    }

    enum class Ack { NotRequested, Accepted, Rejected }

    data class Step(
        val state: State,
        val ack: Ack = Ack.NotRequested,
    )

    enum class Mutant { Reference, StaleResult, PostCompletionResult, LateAfterClose, WrongCompletion, DropOnUnsubscribe, DropNewEffect, DuplicateAck, NoDelivery }

    const val MAX_REQUESTS = 2
    const val MAX_SUBSCRIPTIONS = 2

    val alphabet: List<Input> =
        listOf(
            Input.Request,
            Input.Cancel,
            Input.Result(1),
            Input.Result(2),
            Input.Complete(1),
            Input.Complete(2),
            Input.Subscribe,
            Input.Unsubscribe,
            Input.Acknowledge(1),
            Input.Acknowledge(2),
            Input.Close,
        )

    /** Only issue previously acquired sinks and model at most two collector lifetimes. */
    fun enabled(
        state: State,
        input: Input,
    ): Boolean =
        when (input) {
            Input.Request -> state.issued < MAX_REQUESTS
            is Input.Result -> input.id <= state.issued
            is Input.Complete -> input.id <= state.issued
            Input.Subscribe -> state.collector == Collector.Absent && state.subscriptions < MAX_SUBSCRIPTIONS && !state.closed
            Input.Unsubscribe -> state.collector != Collector.Absent
            else -> true
        }

    fun step(
        state: State,
        input: Input,
        mutant: Mutant = Mutant.Reference,
    ): Step {
        require(enabled(state, input))
        val lateMutation = mutant == Mutant.LateAfterClose && input is Input.Result
        if (state.closed && !lateMutation) {
            return Step(state, if (input is Input.Acknowledge) Ack.Rejected else Ack.NotRequested)
        }
        if (input is Input.Acknowledge) return acknowledge(state, input.id, mutant)
        val next = move(state, input, mutant)
        return Step(if (mutant == Mutant.NoDelivery) next else settleCollector(next))
    }

    private fun move(
        state: State,
        input: Input,
        mutant: Mutant,
    ): State =
        when (input) {
            Input.Request -> {
                val id = state.issued + 1
                state.copy(issued = id, owner = Owner.Running(id), revision = state.revision + 1)
            }

            Input.Cancel -> {
                if (state.owner == Owner.Idle) state else state.copy(owner = Owner.Idle, revision = state.revision + 1)
            }

            is Input.Result -> {
                result(state, input.id, mutant)
            }

            is Input.Complete -> {
                complete(state, input.id, mutant)
            }

            Input.Subscribe -> {
                state.copy(subscriptions = state.subscriptions + 1, collector = Collector.Awaiting)
            }

            Input.Unsubscribe -> {
                unsubscribe(state, mutant)
            }

            is Input.Acknowledge -> {
                error("Acknowledgements are handled with their distinct return value")
            }

            Input.Close -> {
                state.copy(closed = true, effects = emptyList(), collector = Collector.Absent)
            }
        }

    private fun result(
        state: State,
        id: Int,
        mutant: Mutant,
    ): State {
        val wrongRunningOwner = mutant == Mutant.StaleResult && state.owner is Owner.Running
        val completedOwner = mutant == Mutant.PostCompletionResult && state.owner == Owner.Completed(id)
        if (state.owner != Owner.Running(id) && !wrongRunningOwner && !completedOwner) return state
        val effects = if (mutant == Mutant.DropNewEffect) state.effects else state.effects + Effect(id)
        return state.copy(owner = Owner.Idle, value = id, revision = state.revision + 1, effects = effects)
    }

    private fun complete(
        state: State,
        id: Int,
        mutant: Mutant,
    ): State {
        val wrongOwner = mutant == Mutant.WrongCompletion && state.owner is Owner.Running
        return if (state.owner == Owner.Running(id) || wrongOwner) {
            state.copy(owner = Owner.Completed(id), revision = state.revision + 1)
        } else {
            state
        }
    }

    private fun unsubscribe(
        state: State,
        mutant: Mutant,
    ): State {
        val handling = state.collector
        val retained =
            if (mutant == Mutant.DropOnUnsubscribe && handling is Collector.Handling) {
                state.effects.filter { it.id != handling.id }
            } else {
                state.effects
            }
        return state.copy(collector = Collector.Absent, effects = retained)
    }

    private fun acknowledge(
        state: State,
        id: Int,
        mutant: Mutant,
    ): Step {
        val remaining = state.effects.filter { it.id != id }
        val accepted = remaining.size < state.effects.size || (mutant == Mutant.DuplicateAck && state.value == id)
        return Step(state.copy(effects = remaining), if (accepted) Ack.Accepted else Ack.Rejected)
    }

    private fun settleCollector(state: State): State =
        if (state.collector == Collector.Awaiting && state.effects.isNotEmpty()) {
            val head = state.effects.first()
            state.copy(
                effects = listOf(head.copy(attempts = head.attempts + 1)) + state.effects.drop(1),
                collector = Collector.Handling(head.id),
            )
        } else {
            state
        }

    /**
     * Edge assertions are stated independently of the transition algorithm: only a live owner
     * has authority to publish a result; terminal inputs cannot deregister another command;
     * retained effects disappear only on close or a matching acknowledgement, and a waiting
     * collector cannot remain stuck with an available effect in this settled model.
     */
    fun violation(
        before: State,
        input: Input,
        step: Step,
    ): List<String> =
        ownershipViolations(before, input, step.state) +
            acknowledgementViolations(before, input, step.ack) +
            retentionViolations(before, input, step.state)

    private fun ownershipViolations(
        before: State,
        input: Input,
        after: State,
    ): List<String> =
        buildList {
            if (before.closed && after != before) add("closed state changed")
            when (input) {
                is Input.Result -> addAll(resultViolations(before, input.id, after))
                is Input.Complete -> addAll(completionViolations(before, input.id, after))
                else -> Unit
            }
        }

    private fun resultViolations(
        before: State,
        id: Int,
        after: State,
    ): List<String> =
        buildList {
            val ownsResult = !before.closed && before.owner == Owner.Running(id)
            if (ownsResult != (after.revision == before.revision + 1 && after.value == id)) add("result lacks live owner")
            if (!ownsResult && after != before) add("stale result changed state")
            if (ownsResult && after.effects.map { it.id } != before.effects.map { it.id } + id) add("result lost its retained effect")
        }

    private fun completionViolations(
        before: State,
        id: Int,
        after: State,
    ): List<String> =
        buildList {
            val ownsCompletion = !before.closed && before.owner == Owner.Running(id)
            if (ownsCompletion != (after.owner == Owner.Completed(id) && after.revision == before.revision + 1)) add("completion lacks live owner")
            if (!ownsCompletion && after != before) add("stale completion changed state")
        }

    private fun acknowledgementViolations(
        before: State,
        input: Input,
        ack: Ack,
    ): List<String> =
        buildList {
            if (input is Input.Acknowledge) {
                val existed = !before.closed && before.effects.any { it.id == input.id }
                if ((ack == Ack.Accepted) != existed) add("acknowledgement was not pending")
            } else if (ack != Ack.NotRequested) {
                add("unexpected acknowledgement")
            }
        }

    private fun retentionViolations(
        before: State,
        input: Input,
        after: State,
    ): List<String> =
        buildList {
            val removed = before.effects.map { it.id }.filter { id -> after.effects.none { it.id == id } }
            if (input != Input.Close && removed.any { input !is Input.Acknowledge || it != input.id }) {
                add("unacknowledged effect disappeared")
            }
            if (after.collector == Collector.Awaiting && after.effects.isNotEmpty()) add("waiting collector did not receive effect")
            if (after.closed && after.effects.isNotEmpty()) add("closed store retained effects")
            if (after.effects
                    .map { it.id }
                    .distinct()
                    .size != after.effects.size
            ) {
                add("duplicate effect identity")
            }
            if (after.effects.any { it.attempts !in 0..after.subscriptions }) add("delivery exceeds collector lifetime budget")
        }

    data class Edge(
        val before: State,
        val input: Input,
        val after: Step,
        val path: List<Input>,
    )

    data class Counterexample(
        val path: List<Input>,
        val violations: List<String>,
    )

    data class Exploration(
        val states: Int,
        val edges: List<Edge>,
        val failures: List<Counterexample>,
    )

    /**
     * Breadth-first exploration of the entire finite reachable graph, retaining the first
     * witness per state. Thus the first violating edge gives a shortest counterexample
     * (in alphabet order among equal lengths); discarded repeated states have identical futures.
     */
    fun explore(mutant: Mutant = Mutant.Reference): Exploration {
        val initial = State()
        val paths = mutableMapOf(initial to emptyList<Input>())
        val queue = ArrayDeque(listOf(initial))
        val edges = mutableListOf<Edge>()
        val failures = mutableListOf<Counterexample>()
        while (queue.isNotEmpty()) {
            val state = queue.removeFirst()
            for (input in alphabet.filter { enabled(state, it) }) {
                val next = step(state, input, mutant)
                val path = paths.getValue(state) + input
                edges += Edge(state, input, next, path)
                val violations = violation(state, input, next)
                if (violations.isNotEmpty()) {
                    failures += Counterexample(path, violations)
                    // Stop this illegal branch; do not generate schedules from invalid states.
                    continue
                }
                if (next.state !in paths) {
                    paths[next.state] = path
                    queue.addLast(next.state)
                }
            }
        }
        return Exploration(paths.size, edges, failures)
    }
}
