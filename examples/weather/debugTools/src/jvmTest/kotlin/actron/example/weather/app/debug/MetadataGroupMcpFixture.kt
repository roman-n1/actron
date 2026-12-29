@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.developer.inspector.MetadataGroupSlot
import actron.developer.inspector.MetadataGroupWire
import actron.developer.inspector.OwnerApprovedMetadataGroup
import actron.developer.inspector.PrivateMcpReadBridge
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/** Checkout-only non-Weather Store group, not a production app or network listener. */
object MetadataGroupMcpFixture {
    @JvmStatic
    fun main(args: Array<String>) =
        runTest {
            require(args.size == 2)
            val machine = metadataSwitchMachine()
            val first = MetadataSwitchCapture()
            val second = MetadataSwitchCapture()
            val storeA = MachineStore(machine, MetadataSwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(first))
            val storeB = MachineStore(machine, MetadataSwitchState.Off, backgroundScope, coroutineContext = coroutineContext, observers = listOf(second))
            val state = AtomicReference<MetadataGroupSlot>(MetadataGroupSlot.Pending)
            try {
                storeA.start()
                storeB.start()
                runCurrent()
                PrivateMcpReadBridge { MetadataGroupWire.snapshot(state.get()).toString().encodeToByteArray() }.use { bridge ->
                    val vocabularyFile = requireNotNull(bridge.path.resolveSibling("vocabulary.json"))
                    Files.writeString(
                        vocabularyFile,
                        MetadataGroupWire
                            .vocabulary(listOf("switch/first", "switch/second").map { metadataSwitchDefinition(machine, it) })
                            .toString(),
                    )
                    try {
                        withMcpVerifier(args[0], args[1], listOf(bridge.path.toString(), vocabularyFile.toString())) { client ->
                            client.expect("pending")
                            // This local test owner alone creates these read capabilities.
                            val a = first.approved(metadataSwitchDefinition(machine, "switch/first"))
                            val b = second.approved(metadataSwitchDefinition(machine, "switch/second"))
                            OwnerApprovedMetadataGroup(listOf(a, b)).use { group ->
                                state.set(MetadataGroupSlot.Attached(group))
                                client.signal("approved")
                                client.expect("both-idle")
                                storeA.dispatch(MetadataSwitchAction.Toggle)
                                runCurrent()
                                client.signal("first-on")
                                client.expect("independent")
                                a.close()
                                storeB.dispatch(MetadataSwitchAction.Toggle)
                                runCurrent()
                                client.signal("first-revoked")
                                client.expect("second-only")
                                state.set(MetadataGroupSlot.Closed)
                                group.close()
                                client.signal("closed")
                                client.expect("closed-observed")
                            }
                        }
                    } finally {
                        Files.deleteIfExists(vocabularyFile)
                    }
                }
            } finally {
                state.set(MetadataGroupSlot.Closed)
                storeA.closeAndJoin()
                storeB.closeAndJoin()
            }
            println("Two actual non-Weather Stores verified by the official MCP SDK; approval, independent reads and revocation")
        }
}
