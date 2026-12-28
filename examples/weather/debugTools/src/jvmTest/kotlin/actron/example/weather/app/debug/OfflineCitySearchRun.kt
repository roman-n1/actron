package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineClock
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import actron.timetravel.BoundedMachineRecorder
import actron.timetravel.RecordingCodec
import actron.timetravel.RecordingOrigin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.serializer
import kotlin.coroutines.CoroutineContext

/** The app's existing typed CitySearch definition and serializers, never a display history codec. */
internal val citySearchTypedCodec =
    RecordingCodec(CitySearchState.serializer(), CitySearchAction.serializer(), Unit.serializer(), CitySearchEvent.serializer())

internal fun CitySearchState.typedQaPhase(): String =
    when (this) {
        is CitySearchState.Idle -> "Idle"
        is CitySearchState.QueryChanged -> "QueryChanged"
        is CitySearchState.Debouncing -> "Debouncing"
        is CitySearchState.Loading -> "Loading"
        is CitySearchState.Success -> "Success"
        is CitySearchState.Error -> "Error"
    }

/** Encoded once at preview; no live recording, mutable bytes or exporter path is retained. */
internal class PreparedTypedSearchExport(
    private val canonical: String,
    val steps: Int,
    val phase: String,
) {
    val byteCount: Int get() = canonical.encodeToByteArray().size

    fun bytes(): ByteArray = canonical.encodeToByteArray()

    companion object {
        const val FILE_NAME = "city-search.synthetic.typed.actron.json"
        const val MAX_BYTES = 512 * 1024
    }
}

/**
 * A live demo owns a real monotonic clock and real execution dispatcher together. MachineStore's
 * commands/timers inherit the owner scope, not the decision dispatcher. Do not mix an accelerated
 * Compose UI test scheduler with the real clock. The parent Job still owns cancellation.
 */
internal fun liveOfflineCitySearchRun(
    owner: CoroutineScope,
    recordTyped: Boolean,
    observers: List<DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent>> = emptyList(),
): OfflineCitySearchRun = OfflineCitySearchRun(CoroutineScope(owner.coroutineContext + Dispatchers.Default), recordTyped, observers = observers)

/**
 * Test-only offline Store owner shared by the existing desktop demo and its acceptance test.
 * Only an explicit QA start attaches the bounded raw typed recorder, before the first input.
 */
internal class OfflineCitySearchRun(
    scope: CoroutineScope,
    recordTyped: Boolean = false,
    clock: MachineClock = MachineClock.monotonic(),
    coroutineContext: CoroutineContext = Dispatchers.Default,
    observers: List<DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent>> = emptyList(),
) : AutoCloseable {
    private val response = CompletableDeferred<List<CityOption>>()
    private val requestCount = MutableStateFlow(0)
    val requests = requestCount.asStateFlow()
    private val typedLoadingRecorded = MutableStateFlow(false)
    val typedPreviewReady = typedLoadingRecorded.asStateFlow()

    private val machine =
        CitySearchMachine.create {
            requestCount.update { it + 1 }
            response.await()
        }
    private val initial: CitySearchState = CitySearchState.Idle()

    private sealed interface TypedCapture {
        data object Disabled : TypedCapture

        data class Enabled(
            val recorder: BoundedMachineRecorder<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
        ) : TypedCapture
    }

    private val capture =
        MutableStateFlow<TypedCapture>(
            if (recordTyped) TypedCapture.Enabled(BoundedMachineRecorder(machine, initial, capacity = 64)) else TypedCapture.Disabled,
        )

    private val store =
        MachineStore(
            machine,
            initial,
            scope,
            clock = clock,
            coroutineContext = coroutineContext,
            observers =
                when (val mode = capture.value) {
                    TypedCapture.Disabled -> observers
                    is TypedCapture.Enabled -> observers + captureObserver(mode.recorder)
                },
        )

    /**
     * The executor can start the repository before decision observers finish. A request count is
     * not evidence that the typed recorder has appended Loading. Signal only after that append.
     */
    private fun captureObserver(
        recorder: BoundedMachineRecorder<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
    ): DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> =
        object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> by recorder {
            override fun onCommitted(
                input: InputAttribution,
                machineInput: MachineInput<CitySearchAction>,
                decision: Decision<CitySearchState, Unit, CitySearchEvent>,
            ) {
                recorder.onCommitted(input, machineInput, decision)
                if (decision.snapshot.context is CitySearchState.Loading) typedLoadingRecorded.value = true
            }
        }

    fun start() = store.start()

    fun runSyntheticSearch() = store.dispatch(CitySearchAction.ChangeQuery("Synthetic city"))

    fun finishSyntheticSearch() {
        response.complete(emptyList())
    }

    fun prepareTypedExport(): PreparedTypedSearchExport {
        val mode = capture.value
        require(mode is TypedCapture.Enabled) { "Start an explicit QA typed recording first" }
        val view = mode.recorder.capture()
        require(view.origin == RecordingOrigin.InitialSnapshot && view.firstStep == 0L && view.recording.length > 0) {
            "The complete beginning of this synthetic recording is not retained"
        }
        val encoded = citySearchTypedCodec.encode(view.recording)
        val prepared =
            PreparedTypedSearchExport(
                encoded,
                view.recording.length,
                view.recording
                    .snapshotAt(view.recording.length)
                    .context
                    .typedQaPhase(),
            )
        require(prepared.byteCount <= PreparedTypedSearchExport.MAX_BYTES)
        return prepared
    }

    override fun close() {
        capture.value = TypedCapture.Disabled
        store.close()
        response.cancel()
    }
}
