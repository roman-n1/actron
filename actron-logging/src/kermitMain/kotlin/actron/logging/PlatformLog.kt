package actron.logging

import co.touchlab.kermit.Logger.Companion as Kermit

internal actual object PlatformLog {
    actual fun write(
        severity: Logger.Severity,
        tag: String,
        message: () -> String,
    ) {
        when (severity) {
            Logger.Severity.Verbose -> Kermit.v(tag = tag, message = message)
            Logger.Severity.Debug -> Kermit.d(tag = tag, message = message)
            Logger.Severity.Info -> Kermit.i(tag = tag, message = message)
            Logger.Severity.Warn -> Kermit.w(tag = tag, message = message)
            Logger.Severity.Error -> Kermit.e(tag = tag, message = message)
        }
    }

    actual fun write(
        severity: Logger.Severity,
        tag: String,
        throwable: Throwable,
        message: () -> String,
    ) {
        when (severity) {
            Logger.Severity.Verbose -> Kermit.v(throwable = throwable, tag = tag, message = message)
            Logger.Severity.Debug -> Kermit.d(throwable = throwable, tag = tag, message = message)
            Logger.Severity.Info -> Kermit.i(throwable = throwable, tag = tag, message = message)
            Logger.Severity.Warn -> Kermit.w(throwable = throwable, tag = tag, message = message)
            Logger.Severity.Error -> Kermit.e(throwable = throwable, tag = tag, message = message)
        }
    }
}
