@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.developer.session.ReadOnlyMessageSession
import actron.developer.session.ReadOwnerDecision
import actron.developer.session.ReadSessionConsent
import actron.developer.session.ReadSessionReply
import actron.example.weather.core.domain.City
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class OfflineWeatherMessageSessionTest {
    @Test
    fun malformedOrDeniedConnectionCannotGrantItselfOrDisplaceTheCurrentViewer() {
        val router = OfflineWeatherViewerRouter()
        val version = OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Phase.version)
        val a = OfflineWeatherMessageSession(router)
        val b = OfflineWeatherMessageSession(router)
        val c = OfflineWeatherMessageSession(router)
        try {
            router.observe(OfflineSearchPhase.Idle)
            assertAdmission(a.receive(version), OfflineViewerAdmissionSignal.Pending)
            val aRequest = a.pending()
            assertAdmission(a.decideReply(aRequest, true), OfflineViewerAdmissionSignal.Attached)
            assertEquals(OfflineObservationPacket.Phase(1, OfflineSearchPhase.Idle), a.nextPhase())

            assertAdmission(b.receive(version), OfflineViewerAdmissionSignal.Pending)
            val bRequest = b.pending()
            assertEquals(ReadOwnerDecision.Stale, b.decide(aRequest, true))
            val premature = b.receive(OfflineObservationControlWire.encodeNext())
            assertEquals(ReadSessionReply.Closed, premature)
            assertEquals(ReadOwnerDecision.Stale, b.decide(bRequest, true))
            router.observe(OfflineSearchPhase.Loading)
            assertEquals(OfflineObservationPacket.Phase(2, OfflineSearchPhase.Loading), a.nextPhase())

            assertAdmission(c.receive(version), OfflineViewerAdmissionSignal.Pending)
            val cRequest = c.pending()
            val refused = c.decideReply(cRequest, false)
            assertEquals(OfflineViewerAdmissionSignal.Denied, OfflineObservationControlWire.decodeAdmission(refused.finalBytes()))
            assertEquals(ReadOwnerDecision.Stale, c.decide(cRequest, true))
            assertEquals(OfflineObservationPacket.Drained(2), a.nextPhase())

            val invalid = a.receive(byteArrayOf(2))
            assertEquals(ReadSessionReply.Closed, invalid)
            assertEquals(ReadSessionReply.Closed, a.receive(OfflineObservationControlWire.encodeNext()))
            val fresh = OfflineWeatherMessageSession(router)
            try {
                assertAdmission(fresh.receive(version), OfflineViewerAdmissionSignal.Pending)
                assertEquals(ReadOwnerDecision.Stale, fresh.decide(cRequest, true))
                assertAdmission(fresh.decideReply(fresh.pending(), true), OfflineViewerAdmissionSignal.Attached)
                assertEquals(OfflineObservationPacket.Phase(1, OfflineSearchPhase.Loading), fresh.nextPhase())
                router.close()
                val revoked = fresh.receive(OfflineObservationControlWire.encodeNext())
                assertEquals(OfflineObservationPacket.Closed, OfflineObservationWire.decode(revoked.finalBytes(), OfflineObservationMode.Phase))
            } finally {
                fresh.close()
            }
        } finally {
            a.close()
            b.close()
            c.close()
            router.close()
        }
    }

    @Test
    fun incompatibleVersionAndDisconnectReleaseOnlyTheirOwnPendingRequest() {
        val router = OfflineWeatherViewerRouter()
        val version = OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Phase.version)
        val pending = OfflineWeatherMessageSession(router)
        val incompatible = OfflineWeatherMessageSession(router)
        val malformed = OfflineWeatherMessageSession(router)
        val successor = OfflineWeatherMessageSession(router)
        try {
            assertAdmission(pending.receive(version), OfflineViewerAdmissionSignal.Pending)
            val old = pending.pending()
            val denial = incompatible.receive(OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Display.version))
            assertEquals(OfflineViewerAdmissionSignal.Denied, OfflineObservationControlWire.decodeAdmission(denial.finalBytes()))
            assertEquals(ReadSessionConsent.Unavailable, incompatible.pendingRequest)
            assertEquals(ReadSessionReply.Closed, malformed.receive(byteArrayOf(0, 0, 0)))
            assertEquals(old, pending.pending())
            pending.close()
            assertEquals(ReadOwnerDecision.Stale, pending.decide(old, true))

            router.observe(OfflineSearchPhase.Idle)
            assertAdmission(successor.receive(version), OfflineViewerAdmissionSignal.Pending)
            assertEquals(ReadOwnerDecision.Stale, successor.decide(old, true))
            assertAdmission(successor.decideReply(successor.pending(), true), OfflineViewerAdmissionSignal.Attached)
            assertEquals(OfflineObservationPacket.Phase(1, OfflineSearchPhase.Idle), successor.nextPhase())
        } finally {
            pending.close()
            incompatible.close()
            malformed.close()
            successor.close()
            router.close()
        }
    }

    @Test
    fun aMessageViewerCanMissFramesWithoutDelayingTheRealStoreOrSeeingPrivateData() =
        runTest {
            val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
            val response = CompletableDeferred<List<CityOption>>()
            val requests = mutableListOf<String>()
            val observer =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) = router.observe(OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.capture(decision)))
                }
            val store =
                MachineStore(
                    CitySearchMachine.create { query ->
                        requests += query
                        response.await()
                    },
                    CitySearchState.Idle(),
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                    observers = listOf(observer),
                )
            val session = OfflineWeatherMessageSession(router)
            val version = OfflineObservationControlWire.encodeVersionRequest(OfflineObservationMode.Display.version)
            try {
                store.start()
                runCurrent()
                assertAdmission(session.receive(version), OfflineViewerAdmissionSignal.Pending)
                assertAdmission(session.decideReply(session.pending(), true), OfflineViewerAdmissionSignal.Attached)
                val first = assertIs<OfflineObservationPacket.Display>(session.nextDisplay())
                assertEquals(1L, first.ordinal)
                val initial = assertIs<WeatherDisplay.Search>(WeatherLiveSearchSnapshot.decode(first.bytes).screen)
                assertIs<CitySearchState.Idle>(initial.state)

                // No viewer demand until the real search completes. The Store and its timer keep running.
                store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-WEB-QUERY"))
                runCurrent()
                advanceTimeBy(349.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Debouncing>(store.state.value.context)
                assertEquals(emptyList(), requests)
                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertIs<CitySearchState.Loading>(store.state.value.context)
                assertEquals(listOf("PRIVATE-WEB-QUERY"), requests)
                response.complete(listOf(CityOption(City("PRIVATE-WEB-CITY", 61.123456, -73.654321), "PRIVATE-WEB-REGION")))
                runCurrent()
                assertIs<CitySearchState.Success>(store.state.value.context)

                val latest = assertIs<OfflineObservationPacket.Display>(session.nextDisplay())
                assertTrue(latest.ordinal > first.ordinal + 1)
                val frame = WeatherLiveSearchSnapshot.decode(latest.bytes)
                val page = assertIs<WeatherDisplay.Search>(frame.screen)
                assertIs<CitySearchState.Success>(page.state)
                val serialized = latest.bytes.decodeToString()
                assertFalse(serialized.contains("PRIVATE-WEB"))
                assertFalse(serialized.contains("61.123456"))
                assertFalse(serialized.contains("-73.654321"))
                val view = OfflineWeatherObservationView()
                view.accept(OfflineObservationPoll.Ready(OfflineSearchObservation(first.ordinal, OfflineObservationPayload.Display(WeatherLiveSearchSnapshot.decode(first.bytes)))))
                view.accept(OfflineObservationPoll.Ready(OfflineSearchObservation(latest.ordinal, OfflineObservationPayload.Display(frame))))
                val drained = assertIs<OfflineObservationPacket.Drained>(session.nextDisplay())
                assertEquals(latest.ordinal, drained.through)
                view.accept(OfflineObservationPoll.Drained(drained.through))
                assertEquals(OfflineObservationViewStatus.Following(OfflineSearchPhase.Success, latest.ordinal - first.ordinal - 1), view.status)

                session.close()
                assertEquals(ReadSessionReply.Closed, session.receive(OfflineObservationControlWire.encodeNext()))
                val reconnect = OfflineWeatherMessageSession(router)
                try {
                    assertAdmission(reconnect.receive(version), OfflineViewerAdmissionSignal.Pending)
                    assertAdmission(reconnect.decideReply(reconnect.pending(), true), OfflineViewerAdmissionSignal.Attached)
                    val baseline = assertIs<OfflineObservationPacket.Display>(reconnect.nextDisplay())
                    assertEquals(1L, baseline.ordinal)
                    assertEquals(frame, WeatherLiveSearchSnapshot.decode(baseline.bytes))
                    assertEquals(listOf("PRIVATE-WEB-QUERY"), requests)
                } finally {
                    reconnect.close()
                }
            } finally {
                session.close()
                router.close()
                store.closeAndJoin()
                response.cancel()
            }
        }

    private fun assertAdmission(
        reply: ReadSessionReply,
        expected: OfflineViewerAdmissionSignal,
    ) {
        assertEquals(expected, OfflineObservationControlWire.decodeAdmission(reply.frameBytes()))
    }

    private fun ReadOnlyMessageSession<OfflineViewerRequest>.nextPhase(): OfflineObservationPacket = OfflineObservationWire.decode(receive(OfflineObservationControlWire.encodeNext()).frameBytes(), OfflineObservationMode.Phase)

    private fun ReadOnlyMessageSession<OfflineViewerRequest>.nextDisplay(): OfflineObservationPacket = OfflineObservationWire.decode(receive(OfflineObservationControlWire.encodeNext()).frameBytes(), OfflineObservationMode.Display)

    private fun ReadOnlyMessageSession<OfflineViewerRequest>.pending(): OfflineViewerRequest = assertIs<ReadSessionConsent.Pending<OfflineViewerRequest>>(pendingRequest).request

    private fun ReadOnlyMessageSession<OfflineViewerRequest>.decideReply(
        request: OfflineViewerRequest,
        allow: Boolean,
    ): ReadSessionReply = assertIs<ReadOwnerDecision.Respond>(decide(request, allow)).reply

    private fun ReadSessionReply.frameBytes(): ByteArray = assertIs<ReadSessionReply.Frame>(this).bytes

    private fun ReadSessionReply.finalBytes(): ByteArray = assertIs<ReadSessionReply.FinalFrame>(this).bytes
}
