package actron.review

import java.io.File

/** Verification-only JVM entry point, independent of the calibration's expected outcomes. */
internal object SearchObservationExport {
    @JvmStatic
    fun main(args: Array<String>) {
        val output: File = checkNotNull(File(args.single()).absoluteFile)
        checkNotNull(output.parentFile).mkdirs()
        output.writeText(standaloneSearchObservations())
    }
}
