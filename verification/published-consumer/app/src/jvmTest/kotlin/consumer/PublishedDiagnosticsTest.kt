@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package consumer

import actron.diagnostics.CausalTraceHub
import actron.observability.StoreInstanceId
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PublishedDiagnosticsTest {
    @Test
    fun statechartArtifactProvidesOptInCausalTracing() =
        runTest {
            val hub = CausalTraceHub()
            val id = StoreInstanceId("published-trace")
            val store =
                MachineStore(
                    machine,
                    Counter(),
                    CommandHandler { _, _ -> },
                    this,
                    coroutineContext = coroutineContext,
                    observers = listOf(hub.observer(machine, id)),
                )
            try {
                assertEquals(emptyList(), hub.snapshot())
                store.start()
                store.dispatch(Increment)
                runCurrent()
                val event = hub.snapshot().single { it.inputKind == "dispatch" }
                assertEquals(id, event.origin.store)
            } finally {
                store.close()
            }
        }
}
