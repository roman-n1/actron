package actron.example.weather.app.debug

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class TypedLocalSaveResult {
    Saved,
    Cancelled,
    Failed,
}

internal sealed interface TypedQaExportState {
    data object Idle : TypedQaExportState

    data class Preview(
        val prepared: PreparedTypedSearchExport,
    ) : TypedQaExportState

    data object Saving : TypedQaExportState

    data class Finished(
        val result: TypedLocalSaveResult,
    ) : TypedQaExportState

    data object Closed : TypedQaExportState
}

/** Owner-only local selection. Capture is frozen before consent; cancel/close never write or send. */
internal class OfflineTypedExportFlow(
    private val prepare: () -> PreparedTypedSearchExport,
) : AutoCloseable {
    private val mutable = MutableStateFlow<TypedQaExportState>(TypedQaExportState.Idle)
    val state = mutable.asStateFlow()

    fun preview() {
        val current = mutable.value
        if (current !is TypedQaExportState.Idle && current !is TypedQaExportState.Finished) return
        val next =
            try {
                TypedQaExportState.Preview(prepare())
            } catch (_: Exception) {
                // Capture failures may contain raw diagnostic values; show only a local failure state.
                TypedQaExportState.Finished(TypedLocalSaveResult.Failed)
            }
        mutable.compareAndSet(current, next)
    }

    fun cancel() {
        val current = mutable.value
        if (current is TypedQaExportState.Preview) mutable.compareAndSet(current, TypedQaExportState.Idle)
    }

    /** The caller supplies the existing explicit local file chooser, not a transport or automatic destination. */
    fun confirm(save: (String, ByteArray, (TypedLocalSaveResult) -> Unit) -> Unit) {
        val selected = mutable.value
        if (selected !is TypedQaExportState.Preview || !mutable.compareAndSet(selected, TypedQaExportState.Saving)) return
        try {
            save(PreparedTypedSearchExport.FILE_NAME, selected.prepared.bytes()) { result ->
                mutable.compareAndSet(TypedQaExportState.Saving, TypedQaExportState.Finished(result))
            }
        } catch (_: Exception) {
            // Do not leak local file chooser errors or selected paths in the preview.
            mutable.compareAndSet(TypedQaExportState.Saving, TypedQaExportState.Finished(TypedLocalSaveResult.Failed))
        }
    }

    override fun close() {
        mutable.value = TypedQaExportState.Closed
    }
}
