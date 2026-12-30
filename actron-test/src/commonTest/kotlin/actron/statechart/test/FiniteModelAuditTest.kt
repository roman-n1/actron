package actron.statechart.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class FiniteModelAuditTest {
    private val states =
        listOf(
            FiniteModelState("first", "Error"),
            FiniteModelState("second", "Error"),
            FiniteModelState("otherQuery", "Error"),
            FiniteModelState("restored", "Ready"),
            FiniteModelState("dead", "Ready"),
        )
    private val inputs = listOf("Retry", "Dismiss")
    private val transitions =
        listOf(
            FiniteModelTransition("first", "Retry", "first", listOf("request:Moscow")),
            FiniteModelTransition("first", "Dismiss", "first", emptyList()),
            FiniteModelTransition("second", "Retry", "second", listOf("request:Moscow")),
            FiniteModelTransition("second", "Dismiss", "second", emptyList()),
            FiniteModelTransition("otherQuery", "Retry", "otherQuery", listOf("request:Kazan")),
            FiniteModelTransition("otherQuery", "Dismiss", "otherQuery", emptyList()),
            FiniteModelTransition("restored", "Retry", "restored", emptyList()),
            FiniteModelTransition("restored", "Dismiss", "restored", emptyList()),
            FiniteModelTransition("dead", "Retry", "dead", emptyList()),
            FiniteModelTransition("dead", "Dismiss", "dead", emptyList()),
        )

    @Test
    fun equivalentModesAndDifferentRequestPayloadsAreNotConfused() {
        val result = auditFiniteModel(states, inputs, listOf("first", "second", "otherQuery", "restored"), transitions)

        assertEquals(listOf("first", "second", "otherQuery", "restored"), result.reachable)
        assertEquals(listOf("dead"), result.unreachable)
        assertEquals(FiniteModelPath("restored", emptyList<String>()), result.reachablePaths.getValue("restored"))
        assertEquals(listOf(listOf("first", "second"), listOf("otherQuery"), listOf("restored")), result.equivalenceClasses)
        assertEquals(FiniteStateComparison.Equivalent, result.compare("first", "second"))
        assertEquals(FiniteStateComparison.Distinguished(listOf("Retry"), FiniteDifference.StepObservation), result.compare("first", "otherQuery"))
        assertEquals(FiniteStateComparison.Distinguished(emptyList<String>(), FiniteDifference.StateObservation), result.compare("restored", "first"))
        assertEquals(FiniteStateComparison.Equivalent, result.compare("restored", "dead"))
    }

    @Test
    fun shortestDistinguishingInputCanRequireASecondStep() {
        val nodes = listOf("a", "b", "c", "d").map { FiniteModelState(it, "Same UI") }
        val rows =
            listOf(
                FiniteModelTransition("a", "Next", "c", "ignored"),
                FiniteModelTransition("b", "Next", "d", "ignored"),
                FiniteModelTransition("c", "Next", "c", "accepted"),
                FiniteModelTransition("d", "Next", "d", "ignored"),
            )
        val result = auditFiniteModel(nodes, listOf("Next"), listOf("a", "b"), rows)

        assertEquals(listOf("a", "b", "c", "d"), result.reachable)
        assertEquals(FiniteModelPath("a", listOf("Next")), result.reachablePaths.getValue("c"))
        assertEquals(FiniteModelPath("b", listOf("Next")), result.reachablePaths.getValue("d"))
        assertEquals(FiniteStateComparison.Distinguished(listOf("Next", "Next"), FiniteDifference.StepObservation), result.compare("a", "b"))
        assertEquals(result.compare("a", "b"), result.compare("b", "a"))
        assertEquals(listOf(listOf("a"), listOf("b", "d"), listOf("c")), result.equivalenceClasses)
    }

    @Test
    fun missingOrAmbiguousRowsCannotProduceAProof() {
        val starts = listOf("first", "second")
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states, inputs, starts, transitions.dropLast(1)) }
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states, inputs, starts, transitions + transitions.first()) }
        assertFailsWith<IllegalArgumentException> {
            auditFiniteModel(states, inputs, starts, transitions.dropLast(1) + transitions.last().copy(target = "unknown"))
        }
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states + states.first(), inputs, starts, transitions) }
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states, inputs + "Retry", starts, transitions) }
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states, inputs, listOf("unknown"), transitions) }
        assertFailsWith<IllegalArgumentException> { auditFiniteModel(states, inputs, emptyList(), transitions) }

        val result = auditFiniteModel(states, inputs, starts, transitions)
        assertFailsWith<IllegalArgumentException> { result.compare("first", "unknown") }
    }

    @Test
    fun acceptsDocumentedLimitsAndRejectsOversizedOrEmptyTablesBeforeAuditing() {
        val maximumStates = List(128) { FiniteModelState(it, Unit) }
        val emptyRows = emptyList<FiniteModelTransition<Int, Int, Unit>>()
        val maximum = auditFiniteModel(maximumStates, emptyList<Int>(), listOf(0), emptyRows)
        assertEquals(listOf(0), maximum.reachable)
        assertEquals(127, maximum.unreachable.size)
        assertEquals(FiniteStateComparison.Equivalent, maximum.compare(0, 127))

        val tooManyStates =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(maximumStates + FiniteModelState(128, Unit), emptyList<Int>(), listOf(0), emptyRows)
            }
        assertEquals("[Actron] Finite audit requires 1..128 configurations", tooManyStates.message)
        val emptyStates =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(emptyList<FiniteModelState<Int, Unit>>(), emptyList<Int>(), listOf(0), emptyRows)
            }
        assertEquals("[Actron] Finite audit requires 1..128 configurations", emptyStates.message)

        val alphabet = List(64) { it }
        val single = listOf(FiniteModelState(0, Unit))
        val rows = alphabet.map { FiniteModelTransition(0, it, 0, Unit) }
        assertEquals(listOf(0), auditFiniteModel(single, alphabet, listOf(0), rows).reachable)
        val tooManyInputs =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(single, alphabet + 64, listOf(0), rows + FiniteModelTransition(0, 64, 0, Unit))
            }
        assertEquals("[Actron] Finite audit accepts at most 64 distinct inputs", tooManyInputs.message)
    }

    @Test
    fun illegalEntryAndRowIdentitiesAreDiagnosedBeforeComputingEvidence() {
        val duplicateEntries =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(states, inputs, listOf("first", "first"), transitions)
            }
        assertEquals("[Actron] Finite audit requires declared legal entries", duplicateEntries.message)
        val excessiveEntries =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(states, inputs, List(states.size + 1) { "first" }, transitions)
            }
        assertEquals("[Actron] Finite audit requires distinct legal entries", excessiveEntries.message)
        val duplicateRows =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(states, inputs, listOf("first"), transitions.dropLast(1) + transitions.first())
            }
        assertEquals("[Actron] Finite audit contains duplicate rows", duplicateRows.message)
        val undeclaredInput =
            assertFailsWith<IllegalArgumentException> {
                auditFiniteModel(states, inputs, listOf("first"), transitions.dropLast(1) + transitions.last().copy(input = "unknown"))
            }
        assertEquals("[Actron] Finite audit row references undeclared configurations or inputs", undeclaredInput.message)
    }

    @Test
    fun tiesUseDeclaredAlphabetAndResultsDoNotDependOnRowOrder() {
        val nodes = listOf(FiniteModelState("a", Unit), FiniteModelState("b", Unit))
        val alphabet = mutableListOf("Second", "First")
        val rows =
            listOf(
                FiniteModelTransition("a", "First", "a", "accepted"),
                FiniteModelTransition("b", "First", "b", "ignored"),
                FiniteModelTransition("a", "Second", "a", "accepted"),
                FiniteModelTransition("b", "Second", "b", "ignored"),
            )
        val first = auditFiniteModel(nodes, alphabet, listOf("a", "b"), rows)
        val reversed = auditFiniteModel(nodes, alphabet, listOf("a", "b"), rows.reversed())
        alphabet.reverse()

        assertEquals(FiniteStateComparison.Distinguished(listOf("Second"), FiniteDifference.StepObservation), first.compare("a", "b"))
        assertEquals(first.compare("a", "b"), reversed.compare("a", "b"))
        assertEquals(first.equivalenceClasses, reversed.equivalenceClasses)
        assertIs<FiniteStateComparison.Equivalent>(first.compare("a", "a"))
    }

    @Test
    fun emptyAlphabetIsClosedAndOnlyLegalEntriesAreReachable() {
        val nodes = listOf(FiniteModelState("a", Unit), FiniteModelState("b", Unit))
        val result = auditFiniteModel(nodes, emptyList<String>(), listOf("a"), emptyList<FiniteModelTransition<String, String, Unit>>())

        assertEquals(listOf("a"), result.reachable)
        assertEquals(listOf("b"), result.unreachable)
        assertEquals(FiniteStateComparison.Equivalent, result.compare("a", "b"))
    }
}
