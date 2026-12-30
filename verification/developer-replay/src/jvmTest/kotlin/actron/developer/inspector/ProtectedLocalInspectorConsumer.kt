package actron.developer.inspector

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.net.ssl.SSLContext

/** Separate checkout-only application. The local owner stdin is not the MCP connection. */
object ProtectedLocalInspectorConsumer {
    @JvmStatic
    fun main(args: Array<String>) =
        runBlocking {
            require(args.size == 4)
            val identity = loadSelectedReadIdentity(File(args[0]), File(args[1]), File(args[2]))
            val application = RegisteredConsumerApplication(this, "PRIVATE-PROTECTED")
            try {
                val selection = application.start()
                Files.writeString(Path.of(args[3]), MetadataGroupWire.vocabulary(selection.vocabulary()).toString())
                println("ready")
                while (true) {
                    when (readln()) {
                        "session" -> localSession(identity.freshContext(), application, selection)
                        "exit" -> break
                        else -> error("Unknown local owner command")
                    }
                }
            } finally {
                application.closeAndJoin()
            }
        }

    private suspend fun localSession(
        context: SSLContext,
        application: RegisteredConsumerApplication,
        selection: FrozenStructuralSelection,
    ) {
        ProtectedConsumerSession(context, selection::grant, onPending = { println("pending $it") }).use { session ->
            println(session.port)
            while (true) {
                val command = readln()
                if (command == "end") break
                handleOwnerCommand(command, session, application)
            }
        }
        println("ended")
    }

    private suspend fun handleOwnerCommand(
        command: String,
        session: ProtectedConsumerSession,
        application: RegisteredConsumerApplication,
    ) {
        when {
            command.startsWith("grant ") -> {
                println(if (session.grant(command.removePrefix("grant "))) "granted" else "unavailable")
            }

            command.startsWith("deny ") -> {
                println(if (session.deny(command.removePrefix("deny "))) "denied" else "unavailable")
            }

            command == "grant" || command == "deny" -> {
                println("unavailable")
            }

            else -> {
                when (command) {
                    "toggle-first" -> application.toggleFirst()
                    "toggle-second" -> application.toggleSecond()
                    "start-work" -> application.startWork()
                    "finish-work" -> application.finishWork()
                    "revoke-first" -> session.revoke(CONSUMER_FIRST)
                    else -> error("Unknown local owner command")
                }
                println("done")
            }
        }
    }
}
