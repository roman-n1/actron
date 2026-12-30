package actron.example.weather.app.debug

import actron.developer.inspector.InspectorMetadataDefinition
import actron.developer.inspector.InspectorMetadataFrame
import actron.developer.inspector.InspectorMetadataPoll
import actron.developer.inspector.InspectorMetadataRead
import actron.developer.inspector.OwnerApprovedMetadataAttachment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import javax.net.ssl.SSLSocket

private const val LIVE_FORMAT = "actron.weather.mcp-live/1"

internal fun weatherMetadataDefinition(): InspectorMetadataDefinition {
    val definition = WeatherRecording.definitions.single { it.id == "city-search" }
    return InspectorMetadataDefinition(
        "synthetic-city-search/${UUID.randomUUID()}",
        definition.id,
        definition.version,
        definition.structure
            .getValue("states")
            .jsonArray
            .map {
                it.jsonObject
                    .getValue("id")
                    .jsonPrimitive.content
            }.toSet(),
        definition.structure
            .getValue("transitions")
            .jsonArray.size,
    )
}

internal fun OfflineSearchObservation.metadataFrame(): InspectorMetadataFrame {
    val display = payload
    require(display is OfflineObservationPayload.Display) { "Expected display observation" }
    val frame = WeatherLiveSearchSnapshot.decode(WeatherLiveSearchSnapshot.encode(display.frame))
    require(frame.active == listOf(phase.name))
    return InspectorMetadataFrame(ordinal, frame.active, frame.hits.keys.sorted())
}

internal fun InspectorMetadataFrame.weatherDisplayJson(): JsonObject =
    buildJsonObject {
        put("ordinal", ordinal)
        put("phase", active.single())
        putJsonArray("active") { active.forEach { add(it) } }
        putJsonArray("transitions") { transitions.forEach { add(it) } }
    }

private fun OfflineObservationPoll.metadataPoll(): InspectorMetadataPoll =
    when (this) {
        is OfflineObservationPoll.Ready -> InspectorMetadataPoll.Ready(observation.metadataFrame())
        is OfflineObservationPoll.Drained -> InspectorMetadataPoll.Drained(through)
        OfflineObservationPoll.Closed -> InspectorMetadataPoll.Closed
    }

/** The existing local Inspector owner already granted this exact key. No new socket or approval. */
internal fun ownerApprovedWeatherMetadata(
    router: OfflineWeatherViewerRouter,
    key: OfflineViewerAttachment,
): OwnerApprovedMetadataAttachment =
    OwnerApprovedMetadataAttachment(
        weatherMetadataDefinition(),
        poll = { router.poll(key).update.metadataPoll() },
        release = { router.detach(key) },
    )

/**
 * Owns the client side of the existing protected display protocol. Only its single bridge worker
 * reads the connection. The owner future can release a pending read, but cannot mint a grant:
 * the actual ATTACHED byte must still come from the protected provider.
 */
internal class ProtectedWeatherMcpReadSource(
    private val socket: SSLSocket,
    private val ownerDecision: CompletableFuture<Boolean>,
) : AutoCloseable {
    private val input = DataInputStream(socket.inputStream)
    private val output = DataOutputStream(socket.outputStream)
    private var admission: Admission = Admission.AwaitingOwner

    init {
        output.writeInt(OfflineObservationMode.Display.version)
        check(input.readUnsignedByte() == ProtectedOfflineWeatherViewer.PENDING)
    }

    fun snapshot(): JsonObject =
        try {
            if (admission == Admission.AwaitingOwner && ownerDecision.isDone) {
                admission =
                    if (input.readUnsignedByte() == ProtectedOfflineWeatherViewer.ATTACHED) {
                        Admission.Attached(
                            OwnerApprovedMetadataAttachment(
                                weatherMetadataDefinition(),
                                poll = {
                                    output.writeByte(ProtectedOfflineWeatherViewer.NEXT)
                                    ProtectedOfflineWeatherViewer.readObservation(input, OfflineObservationMode.Display).metadataPoll()
                                },
                                release = socket::close,
                            ),
                        )
                    } else {
                        Admission.Closed
                    }
            }
            when (val view = admission) {
                Admission.AwaitingOwner -> unavailable("awaiting_owner")
                is Admission.Attached -> view.attachment.read().weatherJson()
                Admission.Closed -> unavailable("closed")
            }
        } catch (_: IOException) {
            failClosed()
        } catch (_: IllegalArgumentException) {
            failClosed()
        }

    private fun failClosed(): JsonObject {
        close()
        return unavailable("closed")
    }

    private fun InspectorMetadataRead.weatherJson(): JsonObject =
        when (this) {
            is InspectorMetadataRead.Attached -> {
                buildJsonObject {
                    put("format", LIVE_FORMAT)
                    put("status", "attached")
                    putJsonObject("machine") {
                        put("instance", definition.instance)
                        put("definition", definition.definition)
                        put("version", definition.version)
                    }
                    put("known_through", knownThrough)
                    put("drained_through", drainedThrough)
                    putJsonArray("frames") { frames.forEach { add(it.weatherDisplayJson()) } }
                }
            }

            InspectorMetadataRead.Closed -> {
                unavailable("closed")
            }
        }

    private fun unavailable(status: String): JsonObject =
        buildJsonObject {
            put("format", LIVE_FORMAT)
            put("status", status)
        }

    override fun close() {
        val current = admission
        admission = Admission.Closed
        if (current is Admission.Attached) current.attachment.close()
        runCatching { socket.close() }
    }

    private sealed interface Admission {
        data object AwaitingOwner : Admission

        data class Attached(
            val attachment: OwnerApprovedMetadataAttachment,
        ) : Admission

        data object Closed : Admission
    }
}
