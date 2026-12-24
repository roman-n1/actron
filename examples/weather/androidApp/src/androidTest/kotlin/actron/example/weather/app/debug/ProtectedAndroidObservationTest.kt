package actron.example.weather.app.debug

import actron.core.InputAttribution
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchEvent
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineStore
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** Only the disposable emulator harness supplies a trusted local peer and owner decisions. */
class ProtectedAndroidObservationTest {
    @Test
    fun protectedViewerFollowsOneActualAndroidStoreAcrossReconnection() =
        runBlocking {
            val args: Bundle = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("actronProtectedE2e") == "true")
            val folderName = requireNotNull(args.getString("actronProtectedFolder"))
            check(folderName.matches(Regex("actron-protected-[0-9a-f]{32}")))
            val port = requireNotNull(args.getString("actronProtectedPort")).toInt()
            require(port in 1..65535)
            val root: File = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
            val folder = File(root, folderName)
            val tls = loadOfflineDeviceIdentity(folder)
            val router = OfflineWeatherViewerRouter()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val response = CompletableDeferred<List<CityOption>>()
            val loading = CompletableDeferred<Unit>()
            val success = CompletableDeferred<Unit>()
            val requests = AtomicInteger()
            val requestStarted = CompletableDeferred<Unit>()
            val observer =
                object : DecisionObserver<CitySearchState, CitySearchAction, Unit, CitySearchEvent> {
                    override fun onCommitted(
                        input: InputAttribution,
                        machineInput: MachineInput<CitySearchAction>,
                        decision: Decision<CitySearchState, Unit, CitySearchEvent>,
                    ) {
                        val phase = decision.snapshot.context.offlinePhase()
                        router.observe(phase)
                        if (phase == OfflineSearchPhase.Loading) loading.complete(Unit)
                        if (phase == OfflineSearchPhase.Success) success.complete(Unit)
                    }
                }
            val store =
                MachineStore(
                    CitySearchMachine.create {
                        requests.incrementAndGet()
                        requestStarted.complete(Unit)
                        response.await()
                    },
                    CitySearchState.Idle(),
                    scope,
                    observers = listOf(observer),
                )
            try {
                store.start()
                // In the first attempt the independent local owner refuses the connection.
                connect(tls, port, router) { false }
                // Owner control is a local explicit test signal, not a byte from the viewer.
                connect(tls, port, router) {
                    OfflineAndroidOwnerSignal.await(folder, "allow")
                    store.dispatch(CitySearchAction.ChangeQuery("Synthetic private city"))
                    runBlocking {
                        withTimeout(10_000) {
                            loading.await()
                            requestStarted.await()
                        }
                    }
                    true
                }
                check(requests.get() == 1)
                val complete =
                    scope.launch {
                        runInterruptible(Dispatchers.IO) { OfflineAndroidOwnerSignal.await(folder, "complete") }
                        response.complete(emptyList())
                    }
                try {
                    // Same machine, separate authenticated tunnel, fresh local approval.
                    connect(tls, port, router) {
                        OfflineAndroidOwnerSignal.await(folder, "allow-again")
                        true
                    }
                    withTimeout(10_000) { success.await() }
                    check(requests.get() == 1)
                    complete.join()
                } finally {
                    complete.cancel()
                }
            } finally {
                router.close()
                store.closeAndJoin()
                response.cancel()
                scope.cancel()
            }
            val evidence = Bundle().apply { putString("actronProtectedResult", "same-request") }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, evidence)
        }

    private fun connect(
        tls: SSLContext,
        port: Int,
        router: OfflineWeatherViewerRouter,
        approve: (OfflineViewerRequest) -> Boolean,
    ) {
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val socket = tls.socketFactory.createSocket(loopback, port) as SSLSocket
        socket.use {
            socket.enabledProtocols = arrayOf("TLSv1.3")
            ProtectedOfflineWeatherViewer.provideOverReverseTunnel(socket, router, approve)
        }
    }
}
