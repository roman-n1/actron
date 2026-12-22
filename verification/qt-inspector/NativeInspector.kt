package actron.verification.qtinspector

import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.HistorySelection
import actron.timetravel.HistoryTimeline
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.serialization.json.JsonElement
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName

private const val MAX_RECORDING_BYTES = 8 * 1024 * 1024
private val recordingCodec =
    HistoryRecordingCodec("actron.verification.weather-screen/1", JsonElement.serializer(), maxBytes = MAX_RECORDING_BYTES)

private class InspectorSession(
    recording: ByteArray,
) {
    val entries =
        HistoryTimeline
            .fromRecording(recordingCodec.decode(recording))
            .entries.value
            .associateBy { it.id.toString() }
    var selection = HistorySelection<JsonElement>()
}

@OptIn(ExperimentalForeignApi::class)
private typealias Publish = CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>, CPointer<ByteVar>, CPointer<ByteVar>) -> Unit>>

// Verification-only C exports. Use one thread per session; the host must close each handle once.
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_verify_inspector_open")
fun openInspector(
    bytes: CPointer<ByteVar>?,
    count: Int,
): COpaquePointer? {
    if (count !in 1..MAX_RECORDING_BYTES || bytes == null) return null
    return try {
        StableRef.create(InspectorSession(bytes.readBytes(count))).asCPointer()
    } catch (failure: Exception) {
        null
    }
}

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_verify_inspector_close")
fun closeInspector(handle: COpaquePointer?) {
    handle?.asStableRef<InspectorSession>()?.dispose()
}

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_verify_inspector_dispatch")
fun dispatchInspector(
    handle: COpaquePointer?,
    action: Int,
    frameId: CPointer<ByteVar>?,
    publish: Publish?,
    context: COpaquePointer?,
): Int {
    if (handle == null || publish == null) return 1
    val session = handle.asStableRef<InspectorSession>().get()
    val next =
        when (action) {
            0 -> {
                val entry = session.entries[frameId?.toKString()] ?: return 1
                session.selection.select(entry)
            }

            1 -> {
                session.selection.returnToLive()
            }

            2 -> {
                session.selection.previewSelected()
            }

            else -> {
                return 1
            }
        }
    var selected = ""
    var preview = ""
    var snapshot = ""
    next.withSelection { selected = it.id.toString() }
    next.withPreview {
        preview = it.id.toString()
        snapshot = it.snapshot.toString()
    }
    memScoped { publish(context, selected.cstr.getPointer(this), preview.cstr.getPointer(this), snapshot.cstr.getPointer(this)) }
    session.selection = next
    return 0
}
