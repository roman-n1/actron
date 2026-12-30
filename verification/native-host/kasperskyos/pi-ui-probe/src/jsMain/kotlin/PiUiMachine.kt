import actron.core.Action
import actron.core.Event
import actron.statechart.machine.Admission
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.statechart.machine.MachineTime
import actron.statechart.machine.screenMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

private sealed interface Phase {
    data object Idle : Phase

    data object Loading : Phase

    data object Done : Phase
}

private sealed interface Input : Action {
    data object Begin : Input

    data object Finish : Input

    data object Reset : Input

    data object Report : Input
}

// Verification-only native UI boundary. Only the machine owns the current state.
@OptIn(ExperimentalJsExport::class)
@JsExport
class ActronPiUiSession {
    private val machine =
        screenMachine<Phase, Input, Nothing>(DefinitionId("kasperskyos-pi-ui"), DefinitionVersion("1"), Phase.Idle) {
            state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
            state<Phase.Loading> {
                on<Input.Finish> { target { Phase.Done } }
                on<Input.Reset> { target { Phase.Idle } }
            }
            state<Phase.Done> { on<Input.Reset> { target { Phase.Idle } } }
        }
    private var snapshot = machine.decide(machine.initialSnapshot(Phase.Idle), MachineInput.Start(MachineTime.Zero)).snapshot

    // Stable concrete codes for this fixture's C adapter, not a public Actron ABI.
    fun phase(): Int =
        when (snapshot.context) {
            Phase.Idle -> 0
            Phase.Loading -> 1
            Phase.Done -> 2
        }

    fun begin(): Int = dispatch(Input.Begin)

    fun finish(): Int = dispatch(Input.Finish)

    fun reset(): Int = dispatch(Input.Reset)

    private fun dispatch(input: Input): Int {
        val decision = machine.decide(snapshot, MachineInput.Dispatch(input, MachineTime.Zero))
        if (decision.outcome is DecisionOutcome.Ignored) {
            check(decision.snapshot == snapshot)
        }
        snapshot = decision.snapshot
        return phase()
    }
}

private data object Finished : Event

// Real asynchronous Store, owned by a single native screen and its event loop.
@OptIn(ExperimentalJsExport::class)
@JsExport
class ActronPiAsyncSession(
    deadlineMs: Int,
) {
    init {
        require(deadlineMs in 1..30_000)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var events = 0
    private var entries = 0
    private var stopped = 0
    private var closing = false
    private var joined = false
    private val definition =
        screenMachine<Phase, Input, Finished>(DefinitionId("kasperskyos-pi-async-ui"), DefinitionVersion("1"), Phase.Idle) {
            onEvent<Input.Report> { _, _ -> Finished }
            state<Phase.Idle> { on<Input.Begin> { target { Phase.Loading } } }
            state<Phase.Loading> {
                onEnter {
                    entries++
                    try {
                        awaitCancellation()
                    } finally {
                        stopped++
                    }
                }
                after(deadlineMs.milliseconds) { target { Phase.Done } }
                on<Input.Finish> { target { Phase.Done } }
                on<Input.Reset> { target { Phase.Idle } }
            }
            state<Phase.Done> {
                onEnter { dispatch(Input.Report) }
                on<Input.Reset> { target { Phase.Idle } }
            }
        }
    private val store = MachineStore(definition, Phase.Idle, scope, coroutineContext = Dispatchers.Default)
    private val observer = store.observeEvent { events++ }

    init {
        store.start()
    }

    fun phase(): Int =
        when (store.currentState.context) {
            Phase.Idle -> 0
            Phase.Loading -> 1
            Phase.Done -> 2
        }

    fun begin(): Int = dispatch(Input.Begin)

    fun finish(): Int = dispatch(Input.Finish)

    fun reset(): Int = dispatch(Input.Reset)

    fun eventCount(): Int = events

    fun activeEntries(): Int = entries - stopped

    fun startedEntries(): Int = entries

    fun close(): Int {
        if (!closing) {
            closing = true
            scope.launch {
                try {
                    store.closeAndJoin()
                    check(entries == stopped)
                    observer.close()
                    joined = true
                } finally {
                    scope.cancel()
                }
            }
        }
        return if (joined) 1 else 0
    }

    private fun dispatch(input: Input): Int {
        check(!closing)
        check(store.admit(input) == Admission.Accepted)
        return phase()
    }
}

// Fixed JS bridge entry point for QuickJS; each native screen owns its session.
fun main() {
    js("globalThis").actronPiUiCreate = { ActronPiUiSession() }
    js("globalThis").actronPiAsyncCreate = { deadlineMs: Int -> ActronPiAsyncSession(deadlineMs) }
}
