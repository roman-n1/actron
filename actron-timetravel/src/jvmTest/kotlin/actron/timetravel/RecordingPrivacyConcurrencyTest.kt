package actron.timetravel

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class RecordingPrivacyConcurrencyTest {
    @Test
    fun coexistingExportsWithTheSameTypedRuleDoNotShareIdentityMappings() {
        val definition = HistoryDefinition("screen", "1", buildJsonObject {})
        val codec = HistoryRecordingCodec("privacy/concurrent", String.serializer(), definitions = listOf(definition))
        val namespace = RecordingIdentityNamespace<String>()
        val barrier = CyclicBarrier(2)
        val rules =
            mapOf(
                definition to
                    RecordingPrivacyRule<String> { entry, context ->
                        val alias = context.index(namespace, entry.snapshot)
                        barrier.await(10, TimeUnit.SECONDS)
                        entry.copy(snapshot = "Alias $alias")
                    },
            )
        val pool = checkNotNull(Executors.newFixedThreadPool(2))
        try {
            fun export(value: String): Future<String> =
                checkNotNull(
                    pool.submit(
                        Callable {
                            val raw =
                                HistoryRecording(
                                    codec.schema,
                                    listOf(
                                        HistoryRecord(1, HistoryMachine(1, "Screen", definition.id), 0, "1970-01-01T00:00:00Z", HistoryDetails("", "", "", emptyList(), emptyList()), value),
                                    ),
                                    HistoryRecordingMetadata("App", "1970-01-01T00:00:00Z"),
                                    definitions = codec.definitions,
                                )
                            codec
                                .decode(codec.prepareSharedRecording(raw, rules))
                                .entries
                                .single()
                                .snapshot
                        },
                    ),
                )
            val first = export("First")
            val second = export("Second")
            assertEquals("Alias 1", first.get(15, TimeUnit.SECONDS))
            assertEquals("Alias 1", second.get(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }
}
