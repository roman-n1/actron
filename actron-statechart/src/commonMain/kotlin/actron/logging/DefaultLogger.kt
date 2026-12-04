package actron.logging

import kotlin.concurrent.Volatile

/**
 * Default [Logger] implementation. Writes to standard output on every target.
 */
object DefaultLogger : Logger {
    @Volatile
    private var isDisabled = false

    /**
     * Emits a log entry unless this logger has been disabled.
     */
    override fun log(
        severity: Logger.Severity,
        tag: String,
        message: () -> String,
    ) {
        if (isDisabled) return
        println("[${severity.name}] $tag: ${message()}")
    }

    override fun log(
        severity: Logger.Severity,
        tag: String,
        throwable: Throwable,
        message: () -> String,
    ) {
        super.log(severity, tag, throwable, message)
    }

    /**
     * Disables this logger for the rest of the process.
     */
    @Suppress("unused")
    fun disable() {
        isDisabled = true
    }
}
