package actron.developer.action.fixture

import actron.core.Action
import actron.developer.action.AtomicActionWitness
import actron.statechart.machine.MachineStore
import java.io.File

/** Independent process entry point. Never run action witness with a duplicate runtime. */
fun main(args: Array<String>) {
    val expected: File = checkNotNull(File(args.single()).canonicalFile)
    verifyOrigin(MachineStore::class.java, expected)
    verifyOrigin(Action::class.java, expected)
    verifyOrigin(AtomicActionWitness::class.java, expected)
    AtomicActionWitness.verify()
}
