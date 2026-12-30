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
import java.util.Base64
import kotlin.time.Duration.Companion.milliseconds

/** Test-only process. The trusted local harness owns actions and consent, never the WebSocket peer. */
object WeatherBrowserControlFixture {
    @JvmStatic
    fun main(args: Array<String>) =
        runTest {
            require(args.isEmpty())
            val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
            val sessions = BrowserTestSessions(router)
            val response = CompletableDeferred<List<CityOption>>()
            val calls = mutableListOf<String>()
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
                        calls += query
                        response.await()
                    },
                    CitySearchState.Idle(),
                    backgroundScope,
                    clock = MachineClock.monotonic(testScheduler.timeSource),
                    coroutineContext = coroutineContext,
                    observers = listOf(observer),
                )
            try {
                store.start()
                runCurrent()
                println("ready")
                while (true) {
                    val line = readlnOrNull() ?: break
                    val reply =
                        when (line) {
                            "search" -> {
                                store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-BROWSER-QUERY"))
                                runCurrent()
                                advanceTimeBy(349.milliseconds)
                                runCurrent()
                                check(store.state.value.context is CitySearchState.Debouncing && calls.isEmpty())
                                advanceTimeBy(1.milliseconds)
                                runCurrent()
                                check(store.state.value.context is CitySearchState.Loading)
                                check(calls == listOf("PRIVATE-BROWSER-QUERY"))
                                "loading"
                            }

                            "complete" -> {
                                check(response.complete(listOf(CityOption(City("PRIVATE-BROWSER-CITY", 61.123456, -73.654321), "PRIVATE-BROWSER-REGION"))))
                                runCurrent()
                                check(store.state.value.context is CitySearchState.Success)
                                check(calls == listOf("PRIVATE-BROWSER-QUERY"))
                                "success"
                            }

                            "revoke" -> {
                                router.close()
                                "revoked"
                            }

                            else -> {
                                sessions.command(line)
                            }
                        }
                    println(reply)
                    System.out.flush()
                }
            } finally {
                sessions.close()
                router.close()
                store.closeAndJoin()
                response.cancel()
            }
        }
}

private class BrowserTestSessions(
    private val router: OfflineWeatherViewerRouter,
) : AutoCloseable {
    private val sessions = mutableMapOf<Int, ReadOnlyMessageSession<OfflineViewerRequest>>()

    // Only the trusted Python process can select an operation or a connection id.
    fun command(line: String): String {
        val fields = line.split(' ')
        require(fields.size in 2..3)
        val id = fields[1].toInt()
        return when (fields[0]) {
            "open" -> {
                require(fields.size == 2 && sessions.size < 4 && id !in sessions)
                sessions[id] = OfflineWeatherMessageSession(router)
                "opened"
            }

            "binary" -> {
                require(fields.size == 3 && fields[2].length <= 8)
                reply(sessions.getValue(id).receive(Base64.getDecoder().decode(fields[2])))
            }

            "allow", "refuse" -> {
                require(fields.size == 2)
                val session = sessions.getValue(id)
                val request = session.pendingRequest as ReadSessionConsent.Pending<OfflineViewerRequest>
                val decision = session.decide(request.request, fields[0] == "allow") as ReadOwnerDecision.Respond
                reply(decision.reply)
            }

            "disconnect" -> {
                sessions.remove(id)?.close()
                "disconnected"
            }

            else -> {
                error("Unknown local browser fixture command")
            }
        }
    }

    private fun reply(reply: ReadSessionReply): String =
        when (reply) {
            is ReadSessionReply.Frame -> "frame " + Base64.getEncoder().encodeToString(reply.bytes)
            is ReadSessionReply.FinalFrame -> "close " + Base64.getEncoder().encodeToString(reply.bytes)
            ReadSessionReply.Closed -> "close -"
        }

    override fun close() {
        sessions.values.forEach(ReadOnlyMessageSession<OfflineViewerRequest>::close)
        sessions.clear()
    }
}
