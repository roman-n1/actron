package actron.timetravel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One export's identity namespace. Use immutable, app-defined identity keys, not display labels.
 * Ordinals are allocated in first-observed order and their mapping is never included in the file.
 */
class RecordingIdentityNamespace<K : Any>

class RecordingPrivacyContext internal constructor() {
    private sealed interface ExportState {
        class Open(
            val namespaces: MutableMap<RecordingIdentityNamespace<*>, MutableMap<Any, Long>> = mutableMapOf(),
        ) : ExportState

        data object Closed : ExportState
    }

    private var state: ExportState = ExportState.Open()

    fun <K : Any> index(
        namespace: RecordingIdentityNamespace<K>,
        identity: K,
    ): Long {
        val current = state
        check(current is ExportState.Open) { "Export context is closed" }
        val aliases = current.namespaces.getOrPut(namespace) { mutableMapOf() }
        return aliases.getOrPut(identity) { aliases.size.toLong() + 1 }
    }

    internal fun close() {
        state = ExportState.Closed
    }
}

/**
 * Application-owned typed display projection. The whole export shares one context.
 * Register a rule using the exact definition supplied to the recording codec.
 */
fun interface RecordingPrivacyRule<S : Any> {
    fun project(
        entry: HistoryRecord<S>,
        context: RecordingPrivacyContext,
    ): HistoryRecord<S>
}

/**
 * Prepare a display-only archive for preview and confirmation. A missing rule preserves ordinary
 * display data; this is credential filtering, not anonymization. Rules can narrow disclosure,
 * and the final application projection must enforce the application's own required restrictions.
 * The codec, supported credential filter and validation run even with no custom rule.
 *
 * The returned bytes, not the source recording, are the only candidate for delivery. Failures
 * are deliberately reported without original field values. Keep the application policy separate
 * from machine creation and runtime dependencies.
 */
fun <S : Any> HistoryRecordingCodec<S>.prepareSharedRecording(
    recording: HistoryRecording<S>,
    rules: Map<HistoryDefinition, RecordingPrivacyRule<S>> = emptyMap(),
    appProjection: (HistoryRecording<S>, RecordingPrivacyContext) -> HistoryRecording<S> = { source, _ -> source },
): ByteArray =
    try {
        val original = encode(recording)
        val originalTree = Json.parseToJsonElement(original.decodeToString())
        val captured = decode(original)
        require(rules.keys.all { it in definitions })
        val context = RecordingPrivacyContext()
        val byId = definitions.associateBy { it.id }
        require(byId.size == definitions.size)
        val projected =
            try {
                val entries =
                    captured.entries.map { entry ->
                        require(byId.isEmpty() || entry.machine.stableId in byId)
                        byId[entry.machine.stableId]?.let(rules::get)?.project(entry, context) ?: entry
                    }
                appProjection(captured.copy(entries = entries), context)
            } finally {
                context.close()
            }
        require(byId.isEmpty() || projected.entries.all { it.machine.stableId in byId })
        val projectedTree = Json.parseToJsonElement(encode(projected).decodeToString())
        val filter = RecordingCredentials()
        filter.collect(originalTree)
        filter.collect(projectedTree)
        val filtered = filter.clean(projectedTree).toString().encodeToByteArray()
        decode(filtered)
        filtered
    } catch (_: Exception) {
        throw IllegalArgumentException("Recording privacy projection failed")
    }

private const val FILTERED_CREDENTIAL = "[credential removed]"
private const val MAX_CREDENTIAL_VALUES = 512

/**
 * Deliberately bounded: known JSON credential keys, structured StateField paths and supported
 * authorization formats. This is not a DLP detector for arbitrary strings and custom fields.
 */
private class RecordingCredentials {
    private val secrets = mutableSetOf<String>()

    fun collect(node: JsonElement) {
        when (node) {
            is JsonObject -> {
                val field = credentialField(node)
                node.forEach { (key, value) ->
                    if (credentialKey(key) || (field && key == "value")) collectValue(value) else collect(value)
                }
            }

            is JsonArray -> {
                node.forEach(::collect)
            }

            is JsonPrimitive -> {
                if (node.isString) collectText(node.content)
            }
        }
    }

    fun clean(node: JsonElement): JsonElement =
        when (node) {
            is JsonObject -> {
                val field = credentialField(node)
                JsonObject(
                    node.mapValues { (key, value) ->
                        require(secrets.none { it in key })
                        if (credentialKey(key) || (field && key == "value")) JsonPrimitive(FILTERED_CREDENTIAL) else clean(value)
                    },
                )
            }

            is JsonArray -> {
                JsonArray(node.map(::clean))
            }

            is JsonPrimitive -> {
                if (node.isString) {
                    JsonPrimitive(cleanText(node.content))
                } else {
                    require(secrets.none { it in node.content })
                    node
                }
            }
        }

    private fun collectValue(value: JsonElement) {
        require(value is JsonPrimitive && value.isString)
        visitEmbeddedJson(value.content) { decoded ->
            if (decoded is JsonPrimitive && decoded.isString) remember(decoded.content)
        }
        remember(value.content)
        collectText(value.content)
    }

    private fun collectText(text: String) {
        authorization.findAll(text).forEach { remember(it.groupValues[1]) }
        assignments.findAll(text).forEach { remember(it.groupValues[1].trim('"', '\'')) }
        // A quoted JSON string decodes to a shorter string, so collecting it too
        // finds supported keys in escaped legacy payloads without recursion cycles.
        visitEmbeddedJson(text, ::collect)
    }

    private fun cleanText(text: String): String {
        // Both passes collect the non-empty capture from every supported authorization or assignment.
        if (secrets.any { it in text }) return FILTERED_CREDENTIAL
        var result = text
        visitEmbeddedJson(text) { embedded ->
            val cleaned = clean(embedded)
            if (cleaned != embedded) result = cleaned.toString()
        }
        return result
    }

    private fun remember(value: String) {
        if (value.isBlank() || value == FILTERED_CREDENTIAL) return
        secrets += value
        require(secrets.size <= MAX_CREDENTIAL_VALUES)
    }

    private fun credentialField(node: JsonObject): Boolean =
        node["path"]?.let { path ->
            path is JsonPrimitive && path.isString && path.content.split('.', '[', ']', '/').any(::credentialKey)
        } ?: false

    private fun visitEmbeddedJson(
        text: String,
        visit: (JsonElement) -> Unit,
    ) {
        val candidate = text.trimStart()
        when (candidate.firstOrNull()) {
            '{', '[', '"' -> {
                checkEmbeddedDepth(candidate)
                runCatching { Json.parseToJsonElement(candidate) }.onSuccess(visit)
            }

            else -> {}
        }
    }

    private fun checkEmbeddedDepth(text: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEach { char ->
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else {
                when (char) {
                    '"' -> {
                        quoted = true
                    }

                    '{', '[' -> {
                        depth++
                        require(depth <= 64)
                    }

                    '}', ']' -> {
                        depth = (depth - 1).coerceAtLeast(0)
                    }
                }
            }
        }
    }
}

private val credentialKeys = setOf("apikey", "xapikey", "password", "passwd", "authorization", "proxyauthorization", "accesstoken", "refreshtoken", "token", "clientsecret", "secret", "cookie", "setcookie")

private fun credentialKey(key: String): Boolean = key.lowercase().filter(Char::isLetterOrDigit) in credentialKeys

private val authorization = Regex("""\b(?:Bearer|Basic)\s+([^\s,;"']+)""", RegexOption.IGNORE_CASE)
private val assignments =
    Regex("""\b(?:x[_-]?)?(?:api[_-]?key|password|passwd|(?:access|refresh)[_-]?token|client[_-]?secret|token|secret|authorization|cookie)["']?\s*[:=]\s*["']?([^\s,;"'{}\[\]]+)""", RegexOption.IGNORE_CASE)
