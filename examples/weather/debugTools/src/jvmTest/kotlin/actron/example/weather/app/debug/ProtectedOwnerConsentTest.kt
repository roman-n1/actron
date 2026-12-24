package actron.example.weather.app.debug

import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProtectedOwnerConsentTest {
    @Test
    fun approvalIsLocalOneShotAndCannotBeReusedOnReconnect() =
        runTest {
            val consent = ProtectedOwnerConsent()
            assertTrue(consent.connect())
            val first = OfflineViewerRequest()
            val refused = async { consent.await(first) }
            runCurrent()
            assertIs<ProtectedOwnerStatus.Pending>(consent.status.value)
            assertFalse(refused.isCompleted)
            consent.decide(first, false)
            assertFalse(refused.await())
            consent.disconnected()
            assertTrue(consent.connect())
            val second = OfflineViewerRequest()
            val allowed = async { consent.await(second) }
            runCurrent()
            consent.decide(first, true)
            runCurrent()
            assertFalse(allowed.isCompleted)
            consent.decide(second, true)
            assertTrue(allowed.await())
            assertEquals(ProtectedOwnerStatus.Authorized, consent.status.value)
            consent.disconnected()
            assertEquals(ProtectedOwnerStatus.Ready, consent.status.value)
        }

    @Test
    fun unansweredRequestIsDeniedAtTheDeadline() =
        runTest {
            val consent = ProtectedOwnerConsent()
            assertTrue(consent.connect())
            val request = OfflineViewerRequest()
            val awaiting = async { consent.await(request) }
            runCurrent()
            advanceTimeBy(29_999)
            assertFalse(awaiting.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            assertFalse(awaiting.await())
            consent.decide(request, true)
            consent.disconnected()
            assertEquals(ProtectedOwnerStatus.Ready, consent.status.value)
        }

    @Test
    fun closeWhileAwaitingConsentRefusesAndCannotReconnect() =
        runTest {
            val consent = ProtectedOwnerConsent()
            assertTrue(consent.connect())
            assertFalse(consent.connect())
            val request = OfflineViewerRequest()
            val awaiting = async { consent.await(request) }
            runCurrent()
            consent.close()
            assertFalse(awaiting.await())
            consent.decide(request, true)
            consent.disconnected()
            assertEquals(ProtectedOwnerStatus.Closed, consent.status.value)
            assertFalse(consent.connect())
        }
}
