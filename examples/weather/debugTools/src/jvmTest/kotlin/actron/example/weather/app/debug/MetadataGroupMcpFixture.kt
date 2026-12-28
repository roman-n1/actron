@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.statechart.machine.MachineStore
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
            val state = AtomicReference<GroupSlot>(GroupSlot.Pending)
            try {
                storeA.start()
                storeB.start()
                runCurrent()
                PrivateMcpReadBridge { snapshot(state.get()).toString().encodeToByteArray() }.use { bridge ->
                    val vocabularyFile = requireNotNull(bridge.path.resolveSibling("vocabulary.json"))
                    Files.writeString(
                        vocabularyFile,
                        buildJsonObject {
                            put("format", "actron.metadata-vocabulary-fixture/1")
                            putJsonArray("machines") {
                                for (instance in listOf("switch/first", "switch/second")) {
                                    add(
                                        buildJsonObject {
                                            put("instance", instance)
                                            put("definition", machine.id.value)
                                            put("version", machine.version.value)
                                            putJsonArray("nodes") { machine.chart.states.forEach { add(it.id.value) } }
                                            put("transition_count", machine.chart.transitions.size)
                                        },
                                    )
                                }
                            }
                        }.toString(),
                    )
                    try {
                        withMcpVerifier(args[0], args[1], listOf(bridge.path.toString(), vocabularyFile.toString())) { client ->
                            client.expect("pending")
                            // This local test owner alone creates these read capabilities.
                            val a = first.approved(metadataSwitchDefinition(machine, "switch/first"))
                            val b = second.approved(metadataSwitchDefinition(machine, "switch/second"))
                            OwnerApprovedMetadataGroup(listOf(a, b)).use { group ->
                                state.set(GroupSlot.Attached(group))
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
                                state.set(GroupSlot.Closed)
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
                state.set(GroupSlot.Closed)
                storeA.closeAndJoin()
                storeB.closeAndJoin()
            }
            println("Two actual non-Weather Stores verified by the official MCP SDK; approval, independent reads and revocation")
        }

    private fun snapshot(slot: GroupSlot): JsonObject =
        buildJsonObject {
            put("format", "actron.metadata-group-fixture/1")
            if (slot == GroupSlot.Closed) {
                put("status", "closed")
            } else {
                put("status", "observing")
                putJsonArray("machines") {
                    if (slot is GroupSlot.Attached) slot.group.snapshot().forEach { add(metadataJson(it)) }
                }
            }
        }

    private fun metadataJson(entry: InspectorMetadataRead.Attached): JsonObject =
        buildJsonObject {
            putJsonObject("machine") {
                put("instance", entry.definition.instance)
                put("definition", entry.definition.definition)
                put("version", entry.definition.version)
            }
            put("known_through", entry.knownThrough)
            put("drained_through", entry.drainedThrough)
            putJsonArray("frames") { entry.frames.forEach { add(frameJson(it)) } }
        }

    private fun frameJson(frame: InspectorMetadataFrame): JsonObject =
        buildJsonObject {
            put("ordinal", frame.ordinal)
            putJsonArray("active") { frame.active.forEach { add(it) } }
            putJsonArray("transitions") { frame.transitions.forEach { add(it) } }
        }

    private sealed interface GroupSlot {
        data object Pending : GroupSlot

        data class Attached(
            val group: OwnerApprovedMetadataGroup,
        ) : GroupSlot

        data object Closed : GroupSlot
    }
}
