package actron.example.weather.app.debug

import actron.core.Action
import actron.core.Event
import actron.core.InputId
import actron.diagnostics.CausalTraceEvent
import actron.diagnostics.CausalTraceHub
import actron.diagnostics.attributes
import actron.observability.StoreInstanceId
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.EffectKey
import actron.statechart.GuardKey
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Transition
import actron.statechart.Trigger
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.IgnoreReason
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/** Synthetic CPU-only decision witness, not a live Store or Weather recording. */
object McpCausalDecisionFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        val events = observe()
        File(args.single()).apply { parentFile.mkdirs() }.writeText(receipt(events))
    }

    private fun machine(): Machine<Search, SearchAction, String, Event> {
        val idle = StateId("Idle")
        val debounce = StateId("Debouncing")
        val loading = StateId("Loading")
        val success = StateId("Success")
        val query = ActionMatcher.of<SearchAction.Query>("query")
        val found = ActionMatcher.of<SearchAction.Found>("found")
        val chart =
            StateChartDefinition(
                idle,
                listOf(AtomicState(idle), AtomicState(debounce), AtomicState(loading), AtomicState(success)),
                listOf(
                    Transition(idle, debounce, query, effect = EffectKey("query")),
                    Transition(debounce, loading, Trigger.After(350.milliseconds)),
                    Transition(loading, debounce, query, effect = EffectKey("query")),
                    Transition(loading, success, found, guard = GuardKey("revision")),
                ),
            )
        return Machine(DefinitionId("causal-search"), DefinitionVersion("1"), chart) {
            effect("query") { context, action -> context.copy(revision = context.revision + 1, query = (action as SearchAction.Query).text) }
            guard("revision") { snapshot, action -> (action as SearchAction.Found).revision == snapshot.context.revision }
            onEnter(loading) { command(context.query) }
        }
    }

    private fun observe(): List<CausalTraceEvent> {
        val machine = machine()
        val hub = CausalTraceHub(capacity = 6)
        val observer = hub.observer(machine, StoreInstanceId("synthetic-causal-search"))
        var state = machine.initialSnapshot(Search())
        var sequence = 0L

        fun decide(input: MachineInput<SearchAction>) =
            machine
                .decideExplained(state, input)
                .also {
                    observer.onDecided(InputId(++sequence), input, it)
                    state = it.decision.snapshot
                }.decision

        val now = MachineTime.Zero
        decide(MachineInput.Start(now))
        val firstTimer = decide(MachineInput.Dispatch(SearchAction.Query("PRIVATE-QUERY-1"), now)).timersScheduled.single().id
        val first = decide(MachineInput.TimerFired(firstTimer, MachineTime(350.milliseconds))).commands.single().id
        val secondTimer =
            decide(MachineInput.Dispatch(SearchAction.Query("PRIVATE-QUERY-2"), MachineTime(350.milliseconds))).timersScheduled.single().id
        val later = MachineTime(700.milliseconds)
        val second = decide(MachineInput.TimerFired(secondTimer, later)).commands.single().id
        val before = state
        val stale = decide(MachineInput.CommandResult(first, SearchAction.Found(1, "PRIVATE-STALE-RESULT"), later))
        check(stale.outcome == DecisionOutcome.Ignored(IgnoreReason.StaleCommand) && state == before)
        val rejected = decide(MachineInput.Dispatch(SearchAction.Found(1, "PRIVATE-WRONG-REVISION"), later))
        check(rejected.outcome == DecisionOutcome.Ignored(IgnoreReason.NoTransition) && state == before)
        val accepted = decide(MachineInput.CommandResult(second, SearchAction.Found(2, "PRIVATE-FRESH-RESULT"), later))
        check(accepted.isHandled && accepted.transitions.single().index == 3)
        return hub.snapshot().also { check(it.map { event -> event.origin.sequence } == (3L..8L).toList()) }
    }

    /** Existing causal attributes, restricted to this fixture; never serializes a decision or a guard label. */
    private fun receipt(events: List<CausalTraceEvent>): String =
        events.joinToString(
            prefix = """{"format":"actron.synthetic.causal-diagnostics/1","through":"${events.last().origin.sequence}","events":[""",
            postfix = "]}",
        ) { event ->
            val attrs = event.attributes().filterKeys { it in fields }.toMutableMap()
            event.assessment.withSelection { observation ->
                attrs["selection.active"] =
                    observation.active
                        .map { it.value }
                        .sorted()
                        .joinToString(",")
                attrs["selection.candidates"] = observation.candidates.joinToString(",") { "${it.transition.index}:${it.disposition.name}" }
                attrs["selection.guards"] = observation.guards.joinToString(",") { "${it.transition.index}:${it.result}" }
            }
            attrs.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
                // Only known metadata tokens enter this fixture, and no JSON escaping or free text is accepted.
                check(value.matches(Regex("[A-Za-z0-9,:/ _-]*")))
                """"$key":"$value""""
            }
        }

    private val fields =
        setOf(
            "actron.definition",
            "actron.version",
            "actron.store",
            "actron.trace",
            "actron.sequence",
            "actron.input",
            "actron.input.kind",
            "actron.outcome",
            "actron.incomplete",
            "actron.transitions",
            "actron.commands",
            "actron.root.store",
            "actron.root.sequence",
            "actron.root.input",
            "actron.parent.store",
            "actron.parent.sequence",
            "actron.parent.input",
            "actron.command",
            "actron.timer",
        )
}

private data class Search(
    val revision: Int = 0,
    val query: String = "",
)

private sealed interface SearchAction : Action {
    data class Query(
        val text: String,
    ) : SearchAction

    data class Found(
        val revision: Int,
        val result: String,
    ) : SearchAction
}
