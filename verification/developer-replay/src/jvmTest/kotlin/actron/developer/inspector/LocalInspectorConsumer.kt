package actron.developer.inspector

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/** Separate JVM consumer, using only application-owned public Store APIs. Local stdin is the owner, not MCP. */
object LocalInspectorConsumer {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            require(args.isEmpty())
            val definition = consumerDefinition()
            val first = ConsumerMachine(definition, "switch/first", "PRIVATE-CONSUMER-FIRST", this)
            val second = ConsumerMachine(definition, "switch/second", "PRIVATE-CONSUMER-SECOND", this)
            try {
                first.start()
                second.start()
                println("ready")
                var command = readln()
                while (command != "exit") {
                    check(command == "session")
                    localSession(first, second)
                    command = readln()
                }
            } finally {
                first.store.closeAndJoin()
                second.store.closeAndJoin()
            }
        }

    private suspend fun localSession(
        first: ConsumerMachine,
        second: ConsumerMachine,
    ) {
        val state = AtomicReference<MetadataGroupSlot>(MetadataGroupSlot.Pending)
        PrivateMcpReadBridge { MetadataGroupWire.snapshot(state.get()).toString().encodeToByteArray() }.use { bridge ->
            val vocabulary = requireNotNull(bridge.path.resolveSibling("vocabulary.json"))
            try {
                Files.writeString(vocabulary, MetadataGroupWire.vocabulary(listOf(first.definition, second.definition)).toString())
                println(bridge.path)
                when (readln()) {
                    "deny" -> {
                        state.set(MetadataGroupSlot.Closed)
                        println("denied")
                        check(readln() == "end")
                    }

                    "grant" -> {
                        grantedSession(first, second, state)
                    }

                    else -> {
                        error("Owner must grant or deny this session")
                    }
                }
            } finally {
                state.set(MetadataGroupSlot.Closed)
                Files.deleteIfExists(vocabulary)
            }
        }
        println("ended")
    }

    private suspend fun grantedSession(
        first: ConsumerMachine,
        second: ConsumerMachine,
        state: AtomicReference<MetadataGroupSlot>,
    ) {
        first.grant().use { a ->
            second.grant().use { b ->
                OwnerApprovedMetadataGroup(listOf(a, b)).use { group ->
                    state.set(MetadataGroupSlot.Attached(group))
                    try {
                        println("granted")
                        serveOwner(first, second, a)
                    } finally {
                        state.set(MetadataGroupSlot.Closed)
                    }
                }
            }
        }
    }

    private suspend fun serveOwner(
        first: ConsumerMachine,
        second: ConsumerMachine,
        firstRead: OwnerApprovedMetadataAttachment,
    ) {
        while (true) {
            when (readln()) {
                "toggle-first" -> first.toggle()
                "toggle-second" -> second.toggle()
                "revoke-first" -> firstRead.close()
                "end" -> return
                else -> error("Unknown local owner command")
            }
            println("done")
        }
    }
}
