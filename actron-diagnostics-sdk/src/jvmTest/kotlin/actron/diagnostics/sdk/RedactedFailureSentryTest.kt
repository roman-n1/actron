package actron.diagnostics.sdk

import actron.diagnostics.attributes
import io.sentry.Breadcrumb
import io.sentry.IScopes
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.protocol.SentryId
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RedactedFailureSentryTest {
    @Test
    fun breadcrumbsPreserveTheSafeCorrelationMetadataAndOutcomeInOrder() {
        val calls = SentryCalls()
        val sink = SentryDiagnosticSink(calls.scopes)
        val root = diagnosticEvent()
        val failure = diagnosticChild(root.origin, diagnosticFailure("SafeType"))
        val redacted = diagnosticRedactedFailure()
        val events = listOf(root, failure, redacted)

        events.forEach(sink::emit)

        assertEquals(3, calls.breadcrumbs.size)
        events.zip(calls.breadcrumbs).forEach { (event, breadcrumb) ->
            assertEquals("actron", breadcrumb.category)
            assertEquals("statechart", breadcrumb.type)
            assertEquals(event.outcome, breadcrumb.message)
            assertEquals(event.attributes(), breadcrumb.data)
        }
        val (first, failed, redactedBreadcrumb) = calls.breadcrumbs
        assertEquals("handled", first.message)
        assertEquals("failed", failed.message)
        assertEquals("1", failed.getData("actron.parent.sequence"))
        assertEquals("2", failed.getData("actron.sequence"))
        assertEquals("SafeType", failed.getData("actron.failure.type"))
        assertEquals("handled", redactedBreadcrumb.message)
        assertEquals("Command", redactedBreadcrumb.getData("actron.failure.source"))
        assertFalse(checkNotNull(redactedBreadcrumb.data).containsKey("actron.failure.type"))
        assertEquals(2, calls.reports.size)
    }

    @Test
    fun redactedFailureStillReportsErrorWithoutInventingTypeOrThrowable() {
        val calls = SentryCalls()
        val sink = SentryDiagnosticSink(calls.scopes)
        sink.emit(diagnosticEvent())
        sink.emit(diagnosticRedactedFailure())
        assertEquals(2, calls.breadcrumbs.size)
        val report = calls.reports.single()
        assertEquals(SentryLevel.ERROR, report.level)
        assertEquals("Command", report.getExtra("actron.failure.source"))
        assertEquals("handled", report.getExtra("actron.outcome"))
        assertFalse(checkNotNull(report.extras).containsKey("actron.failure.type"))
        assertFalse(report.throwable is Throwable, "redaction must not invent a Throwable")
        assertEquals("workflow", report.getExtra("actron.definition"))
    }
}

private class SentryCalls : InvocationHandler {
    val breadcrumbs = mutableListOf<Breadcrumb>()
    val reports = mutableListOf<SentryEvent>()
    val scopes = Proxy.newProxyInstance(IScopes::class.java.classLoader, arrayOf(IScopes::class.java), this) as IScopes

    override fun invoke(
        proxy: Any,
        method: Method,
        args: Array<out Any>,
    ): Any =
        when (method.name) {
            "addBreadcrumb" -> {
                breadcrumbs += args[0] as Breadcrumb
                Unit
            }

            "captureEvent" -> {
                reports += args[0] as SentryEvent
                SentryId.EMPTY_ID
            }

            else -> {
                error("Unexpected global SDK mutation ${method.name}")
            }
        }
}
