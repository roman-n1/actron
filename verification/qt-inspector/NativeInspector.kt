package actron.verification.qtinspector

import actron.timetravel.HistoryRecordingCodec
import actron.timetravel.HistorySelection
import actron.timetravel.HistoryTimeline
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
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
private typealias Publish = CPointer<CFunction<(COpaquePointer, CPointer<ByteVar>, CPointer<ByteVar>, CPointer<ByteVar>) -> Unit>>

// Verification-only, non-null exports behind InspectorNative.c. The host owns each session.
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_inspector_open_checked")
fun openInspector(
    bytes: CPointer<ByteVar>,
    count: Int,
    result: CPointer<COpaquePointerVar>,
): Int {
    if (count !in 1..MAX_RECORDING_BYTES) return 1
    return try {
        result.pointed.value = StableRef.create(InspectorSession(bytes.readBytes(count))).asCPointer()
        0
    } catch (failure: Exception) {
        1
    }
}

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_inspector_close_checked")
fun closeInspector(handle: COpaquePointer) {
    handle.asStableRef<InspectorSession>().dispose()
}

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@CName("actron_inspector_dispatch_checked")
fun dispatchInspector(
    handle: COpaquePointer,
    action: Int,
    frameId: CPointer<ByteVar>,
    publish: Publish,
    context: COpaquePointer,
): Int {
    val session = handle.asStableRef<InspectorSession>().get()
    val next =
        when (action) {
            0 -> {
                val entry = session.entries.getOrElse(frameId.toKString()) { return 1 }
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
