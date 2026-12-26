@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.statechart.machine

import actron.core.Action
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.AtomicState
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Registered commands never started by a canceled actor remain observable as abandoned. */
class SchedulerCloseDiagnosticTest {
    private data object Ping : Action

    private data object Note : Event

    private val node = StateId("active")
    private val machine =
        Machine<Int, Ping, String, Note>(
            DefinitionId("never-started-scheduler"),
            DefinitionVersion("1"),
            StateChartDefinition(node, listOf(AtomicState(node)), emptyList()),
        ) {
            onAction(node, ActionMatcher.of<Ping>("ping")) {
                context++
                command("first")
                command("second")
            }
        }

    @Test
    fun explicitCloseReportsCommandsCommittedBeforeActorStarts() = checkClose(cancelOwner = false)

    @Test
    fun ownerCancellationReportsCommandsCommittedBeforeActorStarts() = checkClose(cancelOwner = true)

    private fun checkClose(cancelOwner: Boolean) =
        runTest {
            val owner = SupervisorJob()
            val started = mutableListOf<String>()
            val notices = mutableListOf<Pair<List<CommandId>, List<CommandId>>>()
            val observer =
                object : DecisionObserver<Int, Ping, String, Note> {
                    override fun onClosed(
                        queued: List<CommandId>,
                        running: List<CommandId>,
                    ) {
                        notices += queued to running
                    }
                }
            val store =
                MachineStore(
                    machine,
                    0,
                    CommandHandler<String, Ping> { envelope, _ -> started += envelope.command },
                    CoroutineScope(StandardTestDispatcher(testScheduler) + owner),
                    coroutineContext = Dispatchers.Unconfined,
                    observers = listOf(observer),
                )
            try {
                // Core processing is immediate; the separate scheduler actor has not been run.
                assertEquals(Admission.Accepted, store.admit(Ping))
                assertEquals(1, store.currentState.context)
                val registrations =
                    store.currentState.commands.keys
                        .toList()
                assertEquals(2, registrations.size)
                assertEquals(emptyList(), started)
                if (cancelOwner) owner.cancel() else store.close()
                runCurrent()
                store.closeAndJoin()
                assertEquals(emptyList(), started)
                assertEquals(listOf(registrations to emptyList()), notices)
                store.closeAndJoin()
                assertEquals(1, notices.size)
            } finally {
                store.closeAndJoin()
                owner.cancel()
            }
        }
}
