package actron.developer.action.fixture

import actron.core.Action
import actron.developer.action.TransportActionWitness
import actron.statechart.machine.MachineStore
import java.io.File

fun main(args: Array<String>) {
    val expected: File = checkNotNull(File(args.first()).canonicalFile)
    verifyOrigin(MachineStore::class.java, expected)
    verifyOrigin(Action::class.java, expected)
    verifyOrigin(TransportActionWitness::class.java, expected)
    TransportActionWitness.serve(args.drop(1).toTypedArray())
}
