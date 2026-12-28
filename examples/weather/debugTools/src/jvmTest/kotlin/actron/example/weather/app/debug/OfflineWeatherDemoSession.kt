package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import javax.net.ssl.SSLSocket

/** Local demo host. Observation carries only a phase; fixture controls never come from the viewer. */
internal class OfflineWeatherDemoSession(
    scope: CoroutineScope,
    recordTyped: Boolean = false,
) : AutoCloseable {
    private val router = OfflineWeatherViewerRouter()
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val observer =
        object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
            override fun onCommitted(
                input: InputAttribution,
                machineInput: MachineInput<CitySearchAction>,
                decision: Decision<CitySearchState, Unit, CitySearchEvent>,
            ) {
                router.observe(decision.snapshot.context.offlinePhase())
                updates.trySend(Unit)
            }
        }

    private val run = liveOfflineCitySearchRun(scope, recordTyped, observers = listOf(observer))
    val requests = run.requests
    val typedPreviewReady = run.typedPreviewReady

    fun start() = run.start()

    fun runSyntheticSearch() = run.runSyntheticSearch()

    fun finishSyntheticSearch() = run.finishSyntheticSearch()

    fun prepareTypedExport() = run.prepareTypedExport()

    fun serveProtectedViewer(
        socket: SSLSocket,
        approve: (OfflineViewerRequest) -> Boolean,
    ) = ProtectedOfflineWeatherViewer.serve(socket, router, approve)

    fun requestViewer() = router.requestAttach(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION)

    fun cancelViewer(request: OfflineViewerRequest) = router.cancel(request)

    fun allowViewer(request: OfflineViewerRequest) = router.allow(request)

    fun detach(attachment: OfflineViewerAttachment) = router.detach(attachment)

    fun read(attachment: OfflineViewerAttachment): OfflineObservationViewStatus {
        // One latest slot: consume its observation plus the tail-loss watermark.
        // Concurrent producer activity signals another read without accumulating notifications.
        repeat(2) { router.present(router.poll(attachment)) }
        return router.status(attachment)
    }

    suspend fun watch(onUpdate: () -> Unit) {
        updates.consumeEach { onUpdate() }
    }

    override fun close() {
        router.close()
        updates.close()
        run.close()
    }
}
