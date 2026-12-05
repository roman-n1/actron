package actron.persistence.android

import actron.core.Action
import actron.core.Event
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineStore
import actron.statechart.machine.MachineTime
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.noCommandHandler
import actron.statechart.machine.resumeMachineStore
import actron.timetravel.DecodedRecording
import actron.timetravel.Recording
import actron.timetravel.RecordingCodec
import android.os.Bundle
import androidx.annotation.MainThread
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.KSerializer
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer

/** Uses the generated serializer of the screen state. */
@MainThread
inline fun <reified S : Any, A : Action, E : Event> ViewModel.savedScreenStore(
    savedStateHandle: SavedStateHandle,
    key: String,
    machine: ScreenMachine<S, A, E>,
    initial: S,
): MachineStore<S, A, Unit, E> = savedScreenStore(savedStateHandle, key, machine, initial, serializer<S>())

/**
 * Owns a [ScreenMachine] store in this ViewModel and registers its last committed checkpoint
 * with Android saved state. Call on Main, once per stable [key] in this ViewModel. Only the
 * screen state needs a [stateSerializer]; actions and UI effects are not saved.
 *
 * Android can restore the checkpoint when it recreates the same task after killing the process.
 * This is not disk persistence for a new task, force-stop, or task removal. Keep the state small.
 * Invalid, incompatible or oversized data starts from [initial]. Unfinished entry work can restart.
 */
@MainThread
fun <S : Any, A : Action, E : Event> ViewModel.savedScreenStore(
    savedStateHandle: SavedStateHandle,
    key: String,
    machine: ScreenMachine<S, A, E>,
    initial: S,
    stateSerializer: KSerializer<S>,
): MachineStore<S, A, Unit, E> {
    require(key.isNotBlank()) { "A saved screen needs a stable key" }
    val namespacedKey = "actron.screen.$key"
    getCloseable<AutoCloseable>(namespacedKey)?.let { error("A saved screen with this key already exists: $key") }
    val codec = RecordingCodec(stateSerializer, PolymorphicSerializer(Action::class), Unit.serializer(), PolymorphicSerializer(Event::class))
    val clock = MachineClock.monotonic()
    val saved = savedStateHandle.get<Bundle>(namespacedKey)?.getString(CHECKPOINT).orEmpty()
    val candidate =
        if (saved.isNotEmpty() && saved.length <= MAX_CHECKPOINT_CHARS) {
            codec.decode(saved)
        } else {
            DecodedRecording.Invalid("No saved screen")
        }
    val startTime = clock.now()
    val dispatcher = Dispatchers.Main.immediate
    val scope = viewModelScope

    fun fresh() = ScreenStore(MachineStore(machine, initial, scope, clock, dispatcher), MachineTime.Zero)

    val restored =
        if (candidate is DecodedRecording.Decoded && candidate.recording.steps.isEmpty() && candidate.recording.start.snapshot.isStarted) {
            runCatching {
                val checkpoint = candidate.recording.start
                ScreenStore(
                    resumeMachineStore(machine, checkpoint, noCommandHandler(), scope, dispatcher, clock),
                    checkpoint.now,
                )
            }.getOrElse { error ->
                if (error !is IllegalArgumentException) throw error
                fresh()
            }
        } else {
            fresh()
        }
    val store = restored.store
    savedStateHandle.setSavedStateProvider(namespacedKey) {
        val snapshot = store.currentState
        Bundle().apply {
            val checkpoint = ExecutorCheckpoint<S, Unit>(snapshot, restored.offset + (clock.now() - startTime))
            val payload = codec.encode(Recording(machine.id, machine.version, checkpoint, emptyList()))
            if (payload.length <= MAX_CHECKPOINT_CHARS) putString(CHECKPOINT, payload)
        }
    }
    addCloseable(namespacedKey) {
        savedStateHandle.clearSavedStateProvider(namespacedKey)
        store.close()
    }
    return store
}

private class ScreenStore<S : Any, A : Action, E : Event>(
    val store: MachineStore<S, A, Unit, E>,
    val offset: MachineTime,
)

private const val CHECKPOINT = "checkpoint"
private const val MAX_CHECKPOINT_CHARS = 32 * 1024
