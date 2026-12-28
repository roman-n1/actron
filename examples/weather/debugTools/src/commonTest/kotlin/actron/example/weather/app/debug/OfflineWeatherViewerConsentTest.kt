package actron.example.weather.app.debug

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class OfflineWeatherViewerConsentTest {
    @Test
    fun aPendingRequestProvidesNoAttachmentAndCannotBeApprovedByAnotherSession() {
        val router = OfflineWeatherViewerRouter()
        val other = OfflineWeatherViewerRouter()
        val version = OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION
        try {
            val pending = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            val otherPending = assertIs<OfflineViewerRequestResult.Pending>(other.requestAttach(version)).request
            router.observe(OfflineSearchPhase.Loading)
            val fabricated = OfflineViewerAttachment()
            assertEquals(OfflineObservationPoll.Closed, router.poll(fabricated).update)
            assertEquals(OfflineObservationViewStatus.Disconnected, router.status(fabricated))
            assertEquals(OfflineViewerAttachResult.Denied, other.allow(pending))
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(otherPending))
            router.cancel(pending)
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(pending))
            assertEquals(OfflineObservationViewStatus.Disconnected, router.status(fabricated))
            val next = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            val attachment = assertIs<OfflineViewerAttachResult.Attached>(router.allow(next)).key
            router.present(router.poll(attachment))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 0), router.status(attachment))
        } finally {
            router.close()
            other.close()
        }
    }

    @Test
    fun approvedViewerReceivesTheNewestPendingPhaseAndReportsTheSkippedObservations() {
        val router = OfflineWeatherViewerRouter()
        try {
            router.observe(OfflineSearchPhase.Idle)
            val request = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION)).request
            val key = assertIs<OfflineViewerAttachResult.Attached>(router.allow(request)).key
            router.present(router.poll(key))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), router.status(key))

            router.observe(OfflineSearchPhase.Debouncing)
            router.observe(OfflineSearchPhase.Loading)
            router.observe(OfflineSearchPhase.Success)
            router.present(router.poll(key))
            router.present(router.poll(key))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 2), router.status(key))
        } finally {
            router.close()
        }
    }

    @Test
    fun negotiationCannotDisplaceAnExistingViewerUntilTheExactRequestIsAllowed() {
        val router = OfflineWeatherViewerRouter()
        val version = OfflineWeatherViewerRouter.SUPPORTED_PROTOCOL_VERSION
        try {
            router.observe(OfflineSearchPhase.Idle)
            val first = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            val a = assertIs<OfflineViewerAttachResult.Attached>(router.allow(first)).key
            router.present(router.poll(a))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Idle, 0), router.status(a))

            val pending = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            assertEquals(OfflineViewerRequestResult.Busy, router.requestAttach(version))
            assertEquals(OfflineViewerRequestResult.UnsupportedVersion, router.requestAttach(version + 1))
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(first))
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(OfflineViewerRequest()))
            router.cancel(first)
            router.observe(OfflineSearchPhase.Loading)
            router.present(router.poll(a))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Loading, 0), router.status(a))

            router.cancel(pending)
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(pending))
            val next = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(pending))
            router.observe(OfflineSearchPhase.Success)
            val b = assertIs<OfflineViewerAttachResult.Attached>(router.allow(next)).key
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(next))
            assertEquals(OfflineObservationViewStatus.Disconnected, router.status(a))
            router.present(router.poll(b))
            assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, 0), router.status(b))

            val closing = assertIs<OfflineViewerRequestResult.Pending>(router.requestAttach(version)).request
            router.close()
            assertEquals(OfflineViewerAttachResult.Denied, router.allow(closing))
            assertEquals(OfflineViewerRequestResult.Closed, router.requestAttach(version))
            assertEquals(OfflineObservationViewStatus.Disconnected, router.status(b))
        } finally {
            router.close()
        }
    }
}
