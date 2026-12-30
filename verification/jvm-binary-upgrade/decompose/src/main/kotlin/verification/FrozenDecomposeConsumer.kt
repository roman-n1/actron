package verification

import actron.core.Action
import actron.core.Event
import actron.decompose.MachineRestoration
import actron.decompose.retainedMachine
import actron.statechart.machine.Admission
import actron.statechart.machine.CommandHandler
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.Machine
import actron.statechart.machine.typedStateMachine
import actron.timetravel.MachinePersistence
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.backhandler.BackHandler
import com.arkivanov.essenty.instancekeeper.InstanceKeeperDispatcher
import com.arkivanov.essenty.lifecycle.Lifecycle
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.statekeeper.StateKeeper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private data class Counter(
    val count: Int = 0,
)

private data object Increment : Action

private sealed interface Output : Event

private fun codeSource(type: Class<*>): String = File(checkNotNull(checkNotNull(checkNotNull(type.protectionDomain).codeSource).location).toURI()).canonicalPath

fun main(args: Array<String>) {
    check(args.size == 9 && Runtime.version().feature() == 11)
    val classes =
        listOf(
            Machine::class.java,
            MachineRestoration::class.java,
            MachinePersistence::class.java,
            DefaultComponentContext::class.java,
            Lifecycle::class.java,
            InstanceKeeperDispatcher::class.java,
            StateKeeper::class.java,
            BackHandler::class.java,
        )
    classes.zip(args.drop(1)).forEach { (type, expected) ->
        val actual = codeSource(type)
        check(actual == expected) { "Loaded class from unexpected JAR: ${type.name}: $actual" }
        println("LOADED ${type.name} from $actual")
    }
    val keeper = InstanceKeeperDispatcher()
    val started = AtomicInteger(0)
    val cancelled = AtomicInteger(0)
    val running = CompletableDeferred<Unit>()
    val ended = CompletableDeferred<Unit>()
    val definition =
        typedStateMachine<Counter, Increment, String, Output>(
            DefinitionId("frozen-decompose"),
            DefinitionVersion("1"),
            Counter(),
        ) {
            state<Counter> {
                onEnter { command("wait") }
                internal<Increment> { value, _ -> value.copy(count = value.count + 1) }
            }
        }
    Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
        val handler =
            CommandHandler<String, Increment> { _, _ ->
                started.incrementAndGet()
                try {
                    running.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.incrementAndGet()
                    ended.complete(Unit)
                }
            }

        fun install() =
            DefaultComponentContext(LifecycleRegistry(), instanceKeeper = keeper).retainedMachine(
                "counter",
                definition,
                Counter(),
                handler,
                coroutineContext = dispatcher,
                initialActions = listOf(Increment),
            )
        runBlocking {
            withTimeout(15.seconds) {
                val first = install()
                try {
                    running.await()
                    first.state.first { it.context.count == 1 }
                    check(install() === first)
                    first.dispatch(Increment)
                    first.state.first { it.context.count == 2 }
                    check(started.get() == 1)
                } finally {
                    keeper.destroy()
                }
                ended.await()
                check(cancelled.get() == 1 && first.admit(Increment) == Admission.Closed)
            }
        }
    }
    println("Frozen Decompose consumer passed on Java 11 (sha256=${args[0]}, retained identity and count=1/2, one start, one cancellation, closed admission)")
}
