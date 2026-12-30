package actron.developer.inspector

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Shared structural wire for developer-only local reads, with no arbitrary payload encoder. */
internal object MetadataGroupWire {
    fun vocabulary(definitions: List<InspectorMetadataDefinition>): JsonObject =
        buildJsonObject {
            put("format", "actron.metadata-vocabulary-fixture/1")
            putJsonArray("machines") {
                definitions.forEach { definition ->
                    add(
                        buildJsonObject {
                            put("instance", definition.instance)
                            put("definition", definition.definition)
                            put("version", definition.version)
                            putJsonArray("nodes") { definition.nodeIds().forEach { add(it) } }
                            put("transition_count", definition.transitionCount)
                        },
                    )
                }
            }
        }

    fun snapshot(slot: MetadataGroupSlot): JsonObject =
        buildJsonObject {
            put("format", "actron.metadata-group-fixture/1")
            if (slot == MetadataGroupSlot.Closed) {
                put("status", "closed")
            } else {
                put("status", "observing")
                putJsonArray("machines") {
                    if (slot is MetadataGroupSlot.Attached) slot.group.snapshot().forEach { add(metadataJson(it)) }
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
}

internal sealed interface MetadataGroupSlot {
    data object Pending : MetadataGroupSlot

    data class Attached(
        val group: OwnerApprovedMetadataGroup,
    ) : MetadataGroupSlot

    data object Closed : MetadataGroupSlot
}
