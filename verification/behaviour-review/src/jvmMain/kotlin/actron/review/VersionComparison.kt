package actron.review

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.GuardCheck
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ExplainedDecision
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import kotlin.time.Duration.Companion.milliseconds

private data class LegacySearch(
    val generation: Int,
)

private data class CurrentSearch(
    val revision: Long,
)

private data class LegacyFound(
    val generation: Int,
) : Action

private data class CurrentFound(
    val revision: Long,
) : Action

private data class ReplyScript(
    val revision: Int,
    val at: MachineTime,
)

private data class Lookup(
    val revision: Int,
)

private val pendingVersionState = StateId("pending")
private val completeVersionState = StateId("complete")
private val expiredVersionState = StateId("expired")

private fun <C : Any> comparisonDefinition(
    version: String,
    matcher: ActionMatcher,
    request: (C) -> Lookup,
    accepts: (C, Action) -> Boolean,
): Machine<C, Action, Lookup, Event> =
    Machine(
        DefinitionId("search-version-comparison"),
        DefinitionVersion(version),
        StateChartDefinition(
            pendingVersionState,
            listOf(AtomicState(pendingVersionState), AtomicState(completeVersionState), AtomicState(expiredVersionState)),
            listOf(
                Transition(pendingVersionState, completeVersionState, matcher, GuardKey("reply-is-accepted")),
                Transition(pendingVersionState, expiredVersionState, Trigger.After(500.milliseconds)),
            ),
        ),
    ) {
        guard("reply-is-accepted") { snapshot, action -> accepts(snapshot.context, action) }
        onEnter(pendingVersionState) { command(request(context)) }
    }

private data class VersionObservation(
    val active: Set<StateId>,
    val domainRevision: Int,
    val outcome: DecisionOutcome,
    val commands: List<Lookup>,
    val timerDeadlines: List<MachineTime>,
    val guards: List<Pair<String, GuardCheck>>,
)

private fun <C : Any> ExplainedDecision<C, Lookup, Event>.observeVersion(domainRevision: (C) -> Int): VersionObservation =
    VersionObservation(
        decision.snapshot.configuration.active,
        domainRevision(decision.snapshot.context),
        decision.outcome,
        decision.commands.map { it.command },
        decision.snapshot.timers.values
            .map { it.deadline }
            .sorted(),
        explanation.guards.map { it.label to it.result },
    )

private sealed interface VersionFrame {
    data class Observed(
        val value: VersionObservation,
    ) : VersionFrame

    data object Missing : VersionFrame
}

private fun <C : Any> Machine<C, Action, Lookup, Event>.executeVersion(
    context: C,
    domainRevision: (C) -> Int,
    replies: List<ReplyScript>,
    adapt: (ReplyScript) -> Action,
): List<VersionFrame> {
    var snapshot = initialSnapshot(context)
    val inputs = listOf(MachineInput.Start(MachineTime.Zero)) + replies.map { MachineInput.Dispatch(adapt(it), it.at) }
    return buildList {
        for (input in inputs) {
            val result = decideExplained(snapshot, input)
            if (result.decision.outcome is DecisionOutcome.Failed) break
            add(VersionFrame.Observed(result.observeVersion(domainRevision)))
            snapshot = result.decision.snapshot
        }
    }
}

private data class VersionDrift(
    val step: Int,
    val before: VersionObservation,
    val after: VersionObservation,
)

private data class VersionComparison(
    val unexpected: List<VersionDrift>,
    val approved: List<VersionDrift>,
    val missing: List<Int>,
)

private fun compareVersions(
    expectedCount: Int,
    before: List<VersionFrame>,
    after: List<VersionFrame>,
    approved: Set<VersionDrift>,
): VersionComparison {
    require(before.size <= expectedCount && after.size <= expectedCount)
    val observed = mutableListOf<VersionDrift>()
    val missing = mutableListOf<Int>()
    repeat(expectedCount) { step ->
        val old = before.getOrElse(step) { VersionFrame.Missing }
        val new = after.getOrElse(step) { VersionFrame.Missing }
        if (old is VersionFrame.Observed && new is VersionFrame.Observed) {
            if (old.value != new.value) observed += VersionDrift(step, old.value, new.value)
        } else {
            missing += step
        }
    }
    return VersionComparison(observed.filterNot { it in approved }, observed.filter { it in approved }, missing)
}

private fun observedRows(
    name: String,
    reply: ReplyScript,
    frames: List<VersionFrame>,
): List<String> {
    val steps = listOf(MachineTime.Zero, reply.at)
    return steps.mapIndexed { step, now ->
        val frame = frames.getOrElse(step) { VersionFrame.Missing }
        val label = listOf(name, step.toString(), now.sinceStart.inWholeMilliseconds.toString(), if (step == 0) "Start" else "Found(${reply.revision})")
        when (frame) {
            VersionFrame.Missing -> {
                (label + "incomplete").joinToString("\t")
            }

            is VersionFrame.Observed -> {
                val value = frame.value
                val outcome =
                    when (val decision = value.outcome) {
                        DecisionOutcome.Handled -> "handled"
                        is DecisionOutcome.Ignored -> "ignored:${decision.reason}"
                        is DecisionOutcome.Failed -> error("A failed decision cannot produce a complete observation")
                    }
                val fields =
                    listOf(
                        value.active
                            .map { it.value }
                            .sorted()
                            .joinToString(","),
                        value.domainRevision.toString(),
                        outcome,
                        value.commands.joinToString(",") { "lookup:${it.revision}" },
                        value.timerDeadlines.joinToString(",") { it.sinceStart.inWholeMilliseconds.toString() },
                        value.guards.joinToString(",") { "${it.first}:${it.second}" },
                    )
                (label + fields).joinToString("\t")
            }
        }
    }
}

internal data class VersionFixtureReport(
    val summary: String,
    val candidateObservations: String,
)

private fun verifyIncompleteTraces(
    before: List<VersionFrame>,
    after: List<VersionFrame>,
    change: VersionDrift,
) {
    for ((oldTrace, newTrace) in listOf(before.take(1) to after, before to after.take(1), before.take(1) to after.take(1))) {
        val incomplete = compareVersions(2, oldTrace, newTrace, setOf(change))
        check(incomplete.missing == listOf(1) && incomplete.approved.isEmpty() && incomplete.unexpected.isEmpty())
    }
}

private fun legacySearchDefinition() = comparisonDefinition("1", ActionMatcher.of<LegacyFound>("found"), { state: LegacySearch -> Lookup(state.generation) }) { _, _ -> true }

private fun currentSearchDefinition() =
    comparisonDefinition("2", ActionMatcher.of<CurrentFound>("found"), { state: CurrentSearch -> Lookup(state.revision.toInt()) }) { state, action ->
        state.revision == (action as CurrentFound).revision
    }

private const val SEARCH_REVISION = 2
private val staleSearchReply = ReplyScript(1, MachineTime(350.milliseconds))
private val currentSearchReply = staleSearchReply.copy(revision = SEARCH_REVISION)

private data class CurrentSearchRun(
    val stale: List<VersionFrame>,
    val fresh: List<VersionFrame>,
)

private fun runCurrentSearchFixture(): CurrentSearchRun {
    val machine = currentSearchDefinition()
    val initial = CurrentSearch(SEARCH_REVISION.toLong())

    fun run(script: ReplyScript): List<VersionFrame> = machine.executeVersion(initial, { it.revision.toInt() }, listOf(script)) { CurrentFound(it.revision.toLong()) }

    return CurrentSearchRun(run(staleSearchReply), run(currentSearchReply))
}

private fun encodeCurrentSearchObservations(run: CurrentSearchRun): String {
    val rows =
        listOf(
            "actron-search-observations/v1",
            "scenario\tstep\ttime-ms\tinput\tactive\tdomain-revision\toutcome\tcommands\tpending-timers-ms\tguards",
        ) + observedRows("stale-reply", staleSearchReply, run.stale) + observedRows("current-reply", currentSearchReply, run.fresh)
    return rows.joinToString("\n", postfix = "\n")
}

/** Reports observed decisions even when the calibration's expected outcomes no longer hold. */
internal fun standaloneSearchObservations(): String = encodeCurrentSearchObservations(runCurrentSearchFixture())

/** A checked version adapter and observation policy, separate from same-version strict replay. */
internal fun versionComparisonFixture(): VersionFixtureReport {
    val old = legacySearchDefinition()
    val current = runCurrentSearchFixture()
    val initialRevision = SEARCH_REVISION
    val stale = staleSearchReply
    val before = old.executeVersion(LegacySearch(initialRevision), LegacySearch::generation, listOf(stale)) { LegacyFound(it.revision) }
    val after = current.stale
    val expectedStart =
        VersionObservation(
            setOf(pendingVersionState),
            initialRevision,
            DecisionOutcome.Handled,
            listOf(Lookup(initialRevision)),
            listOf(MachineTime(500.milliseconds)),
            emptyList(),
        )
    check(before.first() == VersionFrame.Observed(expectedStart))
    check(after.first() == VersionFrame.Observed(expectedStart))
    val detected = compareVersions(2, before, after, emptySet())
    check(detected.missing.isEmpty() && detected.approved.isEmpty())
    val accepted =
        VersionObservation(
            setOf(completeVersionState),
            initialRevision,
            DecisionOutcome.Handled,
            emptyList(),
            emptyList(),
            listOf("reply-is-accepted" to GuardCheck.Allowed),
        )
    val rejected =
        expectedStart.copy(
            outcome = DecisionOutcome.Ignored(IgnoreReason.NoTransition),
            commands = emptyList(),
            guards = listOf("reply-is-accepted" to GuardCheck.Rejected),
        )
    val change = VersionDrift(1, accepted, rejected)
    check(detected.unexpected == listOf(change))

    val approved = compareVersions(2, before, after, setOf(change))
    check(approved.unexpected.isEmpty() && approved.approved == listOf(change) && approved.missing.isEmpty())
    check(compareVersions(2, before, after, setOf(change.copy(step = 0))).unexpected == listOf(change))

    val fresh = currentSearchReply
    val freshBefore = old.executeVersion(LegacySearch(initialRevision), LegacySearch::generation, listOf(fresh)) { LegacyFound(it.revision) }
    val freshAfter = current.fresh
    check(freshBefore.last() == VersionFrame.Observed(accepted))
    check(freshAfter.last() == VersionFrame.Observed(accepted))
    check(compareVersions(2, freshBefore, freshAfter, setOf(change)) == VersionComparison(emptyList(), emptyList(), emptyList()))
    verifyIncompleteTraces(before, after, change)
    return VersionFixtureReport(
        "Definition 1 → 2: Found(revision=1) at ${stale.at} is the first difference; missing replies remain incomplete.\n",
        encodeCurrentSearchObservations(current),
    )
}
