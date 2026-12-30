package actron.review

import actron.statechart.test.FiniteModelAudit
import actron.statechart.test.FiniteStateComparison
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.system.exitProcess

/** A thin projection of the validated test-kit audit; no second model/minimization engine. */
internal class FiniteAuditReport(
    private val fixture: String,
    private val alphabet: List<String>,
    private val audit: FiniteModelAudit<String, String>,
) {
    fun summary(): CliReply =
        CliReply(
            0,
            buildJsonObject {
                put("mode", "finite_model_audit")
                put("fixture", fixture)
                putJsonArray("inputs") { alphabet.forEach { add(it) } }
                putJsonArray("reachable") { audit.reachable.forEach { add(it) } }
                putJsonArray("unreachable") { audit.unreachable.forEach { add(it) } }
                putJsonArray("equivalence_classes") {
                    audit.equivalenceClasses.forEach { group -> add(buildJsonArray { group.forEach { add(it) } }) }
                }
                putJsonArray("paths") {
                    audit.reachablePaths.forEach { (state, path) ->
                        addJsonObject {
                            put("state", state)
                            put("entry", path.entry)
                            putJsonArray("inputs") { path.inputs.forEach { add(it) } }
                        }
                    }
                }
            },
        )

    fun compare(
        left: String,
        right: String,
    ): CliReply {
        val declared = audit.reachable + audit.unreachable
        if (left !in declared || right !in declared) return CliReply.error("unknown_configuration")
        val comparison = audit.compare(left, right)
        return CliReply(
            if (comparison is FiniteStateComparison.Equivalent) 0 else 1,
            buildJsonObject {
                put("mode", "finite_model_audit")
                put("fixture", fixture)
                put("left", left)
                put("right", right)
                when (comparison) {
                    FiniteStateComparison.Equivalent -> {
                        put("kind", "equivalent")
                    }

                    is FiniteStateComparison.Distinguished -> {
                        put("kind", "distinguished")
                        putJsonArray("inputs") { comparison.inputs.forEach { add(it) } }
                        put("difference", comparison.difference.name)
                    }
                }
            },
        )
    }
}

internal data class CliReply(
    val exit: Int,
    val json: JsonObject,
) {
    companion object {
        fun error(code: String): CliReply = CliReply(2, buildJsonObject { put("error", code) })
    }
}

/** Selected host is this checkout's fixed synthetic fixture, not user-supplied executable input. */
object FiniteAuditCli {
    @JvmStatic
    fun main(args: Array<String>) {
        val reply =
            try {
                when {
                    args.toList() == listOf("audit") -> FiniteRevisionAudit.report().summary()
                    args.size == 3 && args[0] == "compare" -> FiniteRevisionAudit.report().compare(args[1], args[2])
                    else -> CliReply.error("invalid_arguments")
                }
            } catch (_: IllegalArgumentException) {
                CliReply.error("audit_rejected")
            } catch (_: IllegalStateException) {
                CliReply.error("audit_rejected")
            } catch (_: NoSuchElementException) {
                CliReply.error("audit_rejected")
            }
        println(reply.json)
        exitProcess(reply.exit)
    }
}
