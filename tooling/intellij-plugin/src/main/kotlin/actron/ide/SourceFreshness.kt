package actron.ide

import com.intellij.openapi.editor.Document
import java.security.MessageDigest
import java.util.HexFormat

private const val MAX_STAMP_LENGTH = 16_384
private const val MAX_TEXT_LENGTH = 1_048_576

internal enum class SourceNavigation {
    Opened,
    Unmapped,
    Unverified,
    Stale,
}

/** A local content check, not an assertion of the export's identity or authorship. */
internal class SourceFreshness private constructor(
    private val sourceDigests: Map<String, String>,
) {
    fun contains(
        path: String,
        document: Document,
        line: Int,
    ): Boolean =
        line in 1..document.lineCount &&
            document.textLength <= MAX_TEXT_LENGTH &&
            path in sourceDigests &&
            sourceDigests.getValue(path) == digest(document.immutableCharSequence.toString())

    companion object {
        private val invalid = SourceFreshness(emptyMap())
        private val hexDigest = Regex("[0-9a-f]{64}")

        fun read(
            stamp: Document,
            model: Document,
        ): SourceFreshness {
            if (stamp.textLength > MAX_STAMP_LENGTH || model.textLength > MAX_TEXT_LENGTH) return invalid
            val lines =
                stamp.immutableCharSequence
                    .lineSequence()
                    .toList()
                    .dropLastWhile(String::isEmpty)
            if (lines.size < 3 || lines[0] != "actron-source-map-v1" || lines[1] != digest(model.immutableCharSequence.toString())) return invalid
            val sources = mutableMapOf<String, String>()
            for (record in lines.drop(2)) {
                val parts = record.split('\t')
                if (parts.size != 2 || parts[0].isBlank() || !hexDigest.matches(parts[1]) || parts[0] in sources) return invalid
                sources[parts[0]] = parts[1]
            }
            return SourceFreshness(sources)
        }

        private fun digest(text: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
    }
}
