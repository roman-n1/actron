package actron.logging

internal expect object PlatformLog {
    fun write(
        severity: Logger.Severity,
        tag: String,
        message: () -> String,
    )

    fun write(
        severity: Logger.Severity,
        tag: String,
        throwable: Throwable,
        message: () -> String,
    )
}
