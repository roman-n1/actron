package actron.review

import actron.statechart.test.ModelSource
import java.io.File
import java.security.MessageDigest

internal class FixtureSourceMap(
    private val sourcePath: String,
    source: File,
) {
    private val sourceText = source.readText().replace("\r\n", "\n").replace('\r', '\n')

    /** This export has one static fixture. Do not infer arbitrary Kotlin declaration locations. */
    fun locations(): Map<String, ModelSource> =
        mapOf(
            "state:idle" to location("""val idle = StateId("idle")"""),
            "state:sent" to location("""val sent = StateId("sent")"""),
            "transition:0" to location("""ActionMatcher.of<Send>("send")"""),
            "transition:1" to location("""ActionMatcher.of<Retry>("retry")"""),
        )

    fun writeSidecar(
        directory: File,
        modelName: String,
        modelText: String,
    ) {
        File(directory, "$modelName.sources.txt").writeText(
            "actron-source-map-v1\n${stamp(modelText)}\n$sourcePath\t${stamp(sourceText)}\n",
        )
    }

    private fun location(anchor: String): ModelSource {
        val line =
            sourceText
                .lineSequence()
                .withIndex()
                .filter { (_, text) -> anchor in text }
                .single()
                .index + 1
        return ModelSource(sourcePath, line)
    }

    private fun stamp(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.replace("\r\n", "\n").replace('\r', '\n').toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
