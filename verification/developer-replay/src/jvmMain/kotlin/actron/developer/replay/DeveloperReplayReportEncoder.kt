package actron.developer.replay

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Internal adapter receipt, not a new portable Recording or published wire format. */
fun DeveloperReplayAdmission.toDeveloperReport(): JsonObject =
    when (this) {
        is DeveloperReplayAdmission.Typed -> {
            buildJsonObject {
                put("format", "actron.developer.replay/1")
                put("capability", "typed_replay")
                put("definition", key.definition)
                put("version", key.version)
                put("origin", origin.name)
                put(
                    "steps",
                    JsonArray(
                        steps.map { step ->
                            buildJsonObject {
                                put("position", step.position)
                                put("input", step.inputKind)
                                put("time", step.time)
                                put("time_ms", step.timeMillis.toString())
                                put("outcome", step.outcome.reportLabel())
                                put("before", step.before)
                                put("after", step.after)
                            }
                        },
                    ),
                )
                put("checks", JsonArray(checks.map { it.toReport() }))
            }
        }

        is DeveloperReplayAdmission.ViewOnly -> {
            buildJsonObject {
                put("format", "actron.developer.replay/1")
                put("capability", "view_only")
                put("schema", schema)
                put(
                    "entries",
                    JsonArray(
                        entries.map { entry ->
                            buildJsonObject {
                                put("sequence", entry.sequence.toString())
                                put("display", entry.display)
                            }
                        },
                    ),
                )
                put(
                    "known_gaps",
                    JsonArray(
                        knownGaps.map { gap ->
                            buildJsonObject {
                                put("first", gap.first.toString())
                                put("last", gap.last.toString())
                            }
                        },
                    ),
                )
            }
        }

        is DeveloperReplayAdmission.Rejected -> {
            error("Selected artifact not admitted")
        }
    }

private fun NamedReplayCheck.toReport(): JsonObject =
    buildJsonObject {
        put("label", label)
        when (val check = result) {
            is ReplayCheckView.Matched -> {
                put("status", "matched")
                put("count", check.count)
            }

            is ReplayCheckView.Diverged -> {
                put("status", "diverged")
                put("position", check.position)
                put("recorded", check.recorded)
                put("actual", check.actual)
                put("recorded_outcome", check.recordedOutcome.reportLabel())
                put("actual_outcome", check.actualOutcome.reportLabel())
                put("categories", JsonArray(check.categories.map { JsonPrimitive(it.code) }))
                put("identical_projection", check.identicalProjection)
            }
        }
    }

private fun RecordedOutcomeView.reportLabel(): String =
    when (this) {
        RecordedOutcomeView.Handled -> "handled"
        RecordedOutcomeView.Ignored -> "ignored"
        RecordedOutcomeView.IgnoredStale -> "ignored_stale"
        RecordedOutcomeView.Failed -> "failed"
    }
