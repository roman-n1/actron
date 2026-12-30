package consumer

import actron.statechart.test.FiniteDifference
import actron.statechart.test.FiniteModelState
import actron.statechart.test.FiniteModelTransition
import actron.statechart.test.FiniteStateComparison
import actron.statechart.test.auditFiniteModel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Executes the public modeling cookbook against only the independently published tooling artifacts. */
class PublishedFiniteModelTest {
    @Test
    fun retryEffectsDistinguishSameLookingStatesOnThePublishedRuntime() {
        val expectedJava = checkNotNull(System.getProperty("consumer.expected.java.feature", ""))
        if (expectedJava.isNotEmpty()) assertEquals(expectedJava.toInt(), Runtime.version().feature())

        val states =
            listOf(
                FiniteModelState("first", "Error"),
                FiniteModelState("second", "Error"),
                FiniteModelState("otherQuery", "Error"),
                FiniteModelState("dead", "Error"),
            )
        val inputs = listOf("Retry", "Dismiss")
        val rows =
            listOf(
                FiniteModelTransition("first", "Retry", "first", listOf("query:Moscow")),
                FiniteModelTransition("first", "Dismiss", "first", emptyList()),
                FiniteModelTransition("second", "Retry", "second", listOf("query:Moscow")),
                FiniteModelTransition("second", "Dismiss", "second", emptyList()),
                FiniteModelTransition("otherQuery", "Retry", "otherQuery", listOf("query:Kazan")),
                FiniteModelTransition("otherQuery", "Dismiss", "otherQuery", emptyList()),
                FiniteModelTransition("dead", "Retry", "dead", emptyList()),
                FiniteModelTransition("dead", "Dismiss", "dead", emptyList()),
            )
        val audit = auditFiniteModel(states, inputs, listOf("first", "second", "otherQuery"), rows)
        assertEquals(listOf("dead"), audit.unreachable)
        assertEquals(FiniteStateComparison.Equivalent, audit.compare("first", "second"))
        assertEquals(FiniteStateComparison.Distinguished(listOf("Retry"), FiniteDifference.StepObservation), audit.compare("first", "otherQuery"))
    }
}
