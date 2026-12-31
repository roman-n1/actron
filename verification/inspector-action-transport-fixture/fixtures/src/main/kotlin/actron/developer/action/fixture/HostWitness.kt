package actron.developer.action.fixture

import actron.core.Action
import actron.developer.action.CheckoutSourceWitness
import actron.statechart.StateChartDefinition
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.URL
import java.util.Enumeration

private data class Count(
    val value: Int = 0,
)

private data object Increment : Action

internal fun verifyOrigin(
    type: Class<out Any>,
    expected: File,
) {
    val resource = type.name.replace('.', '/') + ".class"
    val loader = checkNotNull(type.classLoader)
    val resources: Enumeration<URL> = checkNotNull(loader.getResources(resource))
    var matches = 0
    while (resources.hasMoreElements()) {
        checkNotNull(resources.nextElement())
        matches++
    }
    check(matches == 1) { "DUPLICATE_RUNTIME:$resource:$matches" }
    val domain = checkNotNull(type.protectionDomain)
    val source = checkNotNull(domain.codeSource)
    val actual: File = checkNotNull(File(checkNotNull(checkNotNull(source.location).toURI())).canonicalFile)
    check(actual == expected) { "UNEXPECTED_RUNTIME:$resource:$actual" }
}

/** Actual ordinary local Store dispatch, no grant, receipt, listener, agent action or remote input. */
fun main(args: Array<String>) =
    runBlocking {
        val expected: File = checkNotNull(File(args.single()).canonicalFile)
        verifyOrigin(MachineStore::class.java, expected)
        verifyOrigin(Action::class.java, expected)
        verifyOrigin(StateChartDefinition::class.java, expected)
        verifyOrigin(CheckoutSourceWitness::class.java, expected)
        check(CheckoutSourceWitness.ID == "checkout-source-composition-only")
        val store =
            MachineStore<Count, Increment, Nothing>(
                id = DefinitionId("checkout-source-composition"),
                version = DefinitionVersion("1"),
                initial = Count(),
                scope = this,
            ) {
                state<Count> { on<Increment> { target { state.copy(value = state.value + 1) } } }
            }
        try {
            verifyOrigin(store.javaClass, expected)
            store.dispatch(Increment)
            val snapshot = withTimeout(10_000) { store.state.first { it.context.value == 1 } }
            check(snapshot.context.value == 1)
            println("CHECKOUT_RUNTIME_ONLY:${snapshot.context.value}")
        } finally {
            store.closeAndJoin()
        }
    }
