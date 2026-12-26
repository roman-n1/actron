package actron.example.weather.app.debug

import actron.core.InputAttribution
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/** Explicit test-classpath-only export. The source remains a synthetic Store, not an installed app. */
object WeatherMcpFixtureExport {
    @JvmStatic
    fun main(args: Array<String>) =
        runTest {
            val receipt = captureWeatherMcpFixture()
            File(args.single()).apply { parentFile.mkdirs() }.writeText(receipt.toString())
        }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.captureWeatherMcpFixture(): JsonObject {
    val router = OfflineWeatherViewerRouter(OfflineObservationMode.Display)
    val response = CompletableDeferred<List<CityOption>>()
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
            CitySearchMachine.create { response.await() },
            CitySearchState.Idle(),
            backgroundScope,
            clock = MachineClock.monotonic(testScheduler.timeSource),
            coroutineContext = coroutineContext,
            observers = listOf(observer),
        )
    try {
        val request = router.requestAttach(OfflineObservationMode.Display.version) as OfflineViewerRequestResult.Pending
        // The local fixture owner explicitly grants THIS attachment. The MCP client does not exist yet.
        val key = (router.allow(request.request) as OfflineViewerAttachResult.Attached).key
        store.start()
        runCurrent()
        // Deliberately leave at least one committed display unread in the latest-snapshot slot.
        store.dispatch(CitySearchAction.ChangeQuery("PRIVATE-MCP-QUERY"))
        runCurrent()
        advanceTimeBy(350.milliseconds)
        runCurrent()
        val loading = router.readDisplay(key, OfflineSearchPhase.Loading)
        check(loading.ordinal > 1) { "Expected the latest-snapshot slot to overwrite an earlier observation" }
        response.complete(listOf(CityOption(City("PRIVATE-MCP-CITY", 61.123456, -73.654321), "PRIVATE-MCP-REGION")))
        runCurrent()
        val success = router.readDisplay(key, OfflineSearchPhase.Success)
        val through = (router.poll(key).update as OfflineObservationPoll.Drained).through
        check(success.ordinal == through && success.ordinal > loading.ordinal)
        router.close()
        check(router.poll(key).update == OfflineObservationPoll.Closed)
        return fixtureReceipt(through, listOf(loading, success))
    } finally {
        router.close()
        store.closeAndJoin()
        response.cancel()
    }
}

private fun OfflineWeatherViewerRouter.readDisplay(
    key: OfflineViewerAttachment,
    phase: OfflineSearchPhase,
): OfflineSearchObservation {
    val observation = (poll(key).update as OfflineObservationPoll.Ready).observation
    check(observation.phase == phase)
    return observation
}

/** Host tooling receipt, deliberately not a replacement for the existing Inspector wire or recording codec. */
private fun fixtureReceipt(
    through: Long,
    observations: List<OfflineSearchObservation>,
): JsonObject =
    buildJsonObject {
        put("format", "actron.weather.mcp-fixture/1")
        putJsonObject("machine") {
            put("instance", "synthetic-city-search")
            val definition = WeatherRecording.definitions.single { it.id == "city-search" }
            put("definition", definition.id)
            put("version", definition.version)
        }
        putJsonObject("delivery") {
            put("kind", "closed")
            put("through", through)
        }
        putJsonArray("frames") {
            observations.forEach { observation ->
                val display = observation.payload as OfflineObservationPayload.Display
                // Reuse the canonical Inspector admission, including schema, graph and redaction checks.
                val frame = WeatherLiveSearchSnapshot.decode(WeatherLiveSearchSnapshot.encode(display.frame))
                add(
                    buildJsonObject {
                        put("ordinal", observation.ordinal)
                        put("phase", observation.phase.name)
                        putJsonArray("active") { frame.active.forEach { add(it) } }
                        putJsonArray("transitions") {
                            frame.hits.keys
                                .sorted()
                                .forEach { add(it) }
                        }
                    },
                )
            }
        }
    }
