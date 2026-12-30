package actron.example.weather.app.debug

import actron.developer.session.ReadOnlyMessageSession
import actron.developer.session.ReadSessionAttach
import actron.developer.session.ReadSessionEndpoint
import actron.developer.session.ReadSessionReply
import actron.developer.session.ReadSessionRequest
import actron.developer.session.ReadSessionSource

/** Weather binds its existing router and observation format to the common read-only lifecycle. */
internal fun OfflineWeatherMessageSession(router: OfflineWeatherViewerRouter): ReadOnlyMessageSession<OfflineViewerRequest> = ReadOnlyMessageSession(WeatherSessionEndpoint(router))

private class WeatherSessionEndpoint(
    private val router: OfflineWeatherViewerRouter,
) : ReadSessionEndpoint<OfflineViewerRequest> {
    override fun request(version: Int): ReadSessionRequest<OfflineViewerRequest> =
        when (val result = router.requestAttach(version)) {
            is OfflineViewerRequestResult.Pending -> ReadSessionRequest.Pending(result.request)
            else -> ReadSessionRequest.Denied
        }

    override fun cancel(request: OfflineViewerRequest) = router.cancel(request)

    override fun allow(request: OfflineViewerRequest): ReadSessionAttach =
        when (val attached = router.allow(request)) {
            is OfflineViewerAttachResult.Attached -> ReadSessionAttach.Owned(WeatherSessionSource(router, attached.key))
            OfflineViewerAttachResult.Denied -> ReadSessionAttach.Denied
        }
}

private class WeatherSessionSource(
    private val router: OfflineWeatherViewerRouter,
    private val key: OfflineViewerAttachment,
) : ReadSessionSource {
    override fun next(): ReadSessionReply {
        val packet =
            when (val update = router.poll(key).update) {
                is OfflineObservationPoll.Ready -> {
                    val observation = update.observation
                    when (val payload = observation.payload) {
                        is OfflineObservationPayload.PhaseOnly -> OfflineObservationPacket.Phase(observation.ordinal, payload.phase)
                        is OfflineObservationPayload.Display -> OfflineObservationPacket.Display(observation.ordinal, WeatherLiveSearchSnapshot.encode(payload.frame))
                    }
                }

                is OfflineObservationPoll.Drained -> {
                    OfflineObservationPacket.Drained(update.through)
                }

                OfflineObservationPoll.Closed -> {
                    OfflineObservationPacket.Closed
                }
            }
        val bytes = OfflineObservationWire.encode(packet)
        return if (packet == OfflineObservationPacket.Closed) ReadSessionReply.FinalFrame(bytes) else ReadSessionReply.Frame(bytes)
    }

    override fun close() = router.detach(key)
}
