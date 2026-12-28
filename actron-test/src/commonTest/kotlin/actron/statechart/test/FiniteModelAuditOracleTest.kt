package actron.statechart.test

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FiniteModelAuditOracleTest {
    @Test
    fun finiteRefinementAgreesWithExhaustiveShortContinuationOracle() {
        val random = Random(541)
        val alphabet = listOf(0, 1)
        // Four configurations, two inputs. At most three refinements can split four
        // configurations; enumerate every word up to length three independently.
        val words =
            listOf(emptyList<Int>()) + alphabet.map { listOf(it) } +
                alphabet.flatMap { a -> alphabet.map { b -> listOf(a, b) } } +
                alphabet.flatMap { a -> alphabet.flatMap { b -> alphabet.map { c -> listOf(a, b, c) } } }

        repeat(200) {
            val states = (0..3).map { FiniteModelState(it, random.nextInt(2)) }
            val rows =
                states.flatMap { source ->
                    alphabet.map { input ->
                        FiniteModelTransition(source.id, input, random.nextInt(4), random.nextInt(2))
                    }
                }
            val audit = auditFiniteModel(states, alphabet, states.map { it.id }, rows)
            for (left in states.indices) {
                for (right in states.indices) {
                    val expected = expectedComparison(states, rows, left, right, words)
                    assertEquals(expected, audit.compare(left, right), "Seed 541, case $it, pair $left/$right")
                    assertEquals(
                        expected == FiniteStateComparison.Equivalent,
                        audit.equivalenceClasses.any { left in it && right in it },
                    )
                }
            }
        }
    }

    private fun expectedComparison(
        states: List<FiniteModelState<Int, Int>>,
        rows: List<FiniteModelTransition<Int, Int, Int>>,
        left: Int,
        right: Int,
        words: List<List<Int>>,
    ): FiniteStateComparison<Int> {
        val distinguishing = words.filter { trace(states, rows, left, it) != trace(states, rows, right, it) }
        if (distinguishing.isEmpty()) return FiniteStateComparison.Equivalent
        val word = distinguishing.first()
        val a = trace(states, rows, left, word)
        val b = trace(states, rows, right, word)
        val index = a.indices.first { a[it] != b[it] }
        val difference = if (index % 2 == 0) FiniteDifference.StateObservation else FiniteDifference.StepObservation
        return FiniteStateComparison.Distinguished(word, difference)
    }

    private fun trace(
        states: List<FiniteModelState<Int, Int>>,
        rows: List<FiniteModelTransition<Int, Int, Int>>,
        start: Int,
        word: List<Int>,
    ): List<Int> =
        buildList {
            var current = start
            add(states[current].observation)
            for (input in word) {
                val row = rows.single { it.source == current && it.input == input }
                add(row.observation)
                current = row.target
                add(states[current].observation)
            }
        }

    @Test
    fun oversizedTablesDoNotYieldAResult() {
        val nodes = (0..128).map { FiniteModelState(it, Unit) }
        assertFailsWith<IllegalArgumentException> {
            auditFiniteModel(nodes, emptyList<Int>(), listOf(0), emptyList<FiniteModelTransition<Int, Int, Unit>>())
        }
        assertFailsWith<IllegalArgumentException> {
            auditFiniteModel(listOf(nodes.first()), (0..64).toList(), listOf(0), emptyList<FiniteModelTransition<Int, Int, Unit>>())
        }
    }
}
