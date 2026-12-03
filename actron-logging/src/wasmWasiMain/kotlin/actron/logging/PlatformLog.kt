package actron.logging

internal actual object PlatformLog {
    actual fun write(
        severity: Logger.Severity,
        tag: String,
        message: () -> String,
    ) {
        println("[${severity.name}] $tag: ${message()}")
    }

    actual fun write(
        severity: Logger.Severity,
        tag: String,
        throwable: Throwable,
        message: () -> String,
    ) {
        write(severity, tag, message)
        println(throwable.stackTraceToString())
    }
}
