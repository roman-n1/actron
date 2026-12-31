package verification.ordinary

import actron.core.Action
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

private fun verifyOrigin(
    type: Class<out Any>,
    expected: File,
) {
    val resource = type.name.replace('.', '/') + ".class"
    val loader = checkNotNull(type.classLoader)
    val resources: Enumeration<URL> = checkNotNull(loader.getResources(resource))
    var count = 0
    while (resources.hasMoreElements()) {
        checkNotNull(resources.nextElement())
        count++
    }
    check(count == 1) { "DUPLICATE_RUNTIME:$resource:$count" }
    val domain = checkNotNull(type.protectionDomain)
    val source = checkNotNull(domain.codeSource)
    val actual = checkNotNull(File(checkNotNull(checkNotNull(source.location).toURI())).canonicalFile)
    check(actual == expected) { "UNEXPECTED_RUNTIME:$resource:$actual" }
}

fun main(args: Array<String>) =
    runBlocking {
        val expected = checkNotNull(File(args.single()).canonicalFile)
        verifyOrigin(MachineStore::class.java, expected)
        verifyOrigin(StateChartDefinition::class.java, expected)
        verifyOrigin(Action::class.java, expected)
        val loader = checkNotNull(MachineStore::class.java.classLoader)
        for (marker in listOf(
            "actron/developer/action/DebugActionAuthority.class",
            "actron/developer/action/MachineReceiptTicket.class",
            "actron/statechart/machine/ReceiptCompletion.class",
        )) {
            check(!checkNotNull(loader.getResources(marker)).hasMoreElements()) { "DEVELOPER_CLASS_ON_NORMAL_CLASSPATH:$marker" }
        }
        val store =
            MachineStore<Count, Increment, Nothing>(
                id = DefinitionId("ordinary-action-boundary"),
                version = DefinitionVersion("1"),
                initial = Count(),
                scope = this,
            ) {
                state<Count> { on<Increment> { target { state.copy(value = state.value + 1) } } }
            }
        try {
            verifyOrigin(store.javaClass, expected)
            store.dispatch(Increment)
            val snapshot = withTimeout(5_000) { store.state.first { it.context.value == 1 } }
            check(snapshot.context.value == 1)
            println("ORDINARY_RUNTIME_ONLY:1")
        } finally {
            store.closeAndJoin()
        }
    }
