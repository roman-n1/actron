package actron.developer.inspector

import actron.developer.session.ReadOwnerDecision
import actron.developer.session.ReadSessionConsent
import actron.developer.session.ReadSessionControl
import actron.developer.session.ReadSessionReply
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class MetadataGroupReadSessionTest {
    @Test
    fun exactLocalConsentControlsTwoActualStoresAndFreshSession() =
        runBlocking {
            val machine = consumerDefinition()
            val first = ConsumerMachine(machine, "switch/first", "PRIVATE-SESSION-FIRST", this)
            val second = ConsumerMachine(machine, "switch/second", "PRIVATE-SESSION-SECOND", this)
            val granted = mutableListOf<OwnerApprovedMetadataAttachment>()

            fun session() =
                metadataReadSession {
                    val attachments = listOf(first.grant(), second.grant())
                    granted.addAll(attachments)
                    MetadataOwnerGrant.Granted(OwnerApprovedMetadataGroup(attachments))
                }
            try {
                first.start()
                second.start()
                first.toggle()
                val denied = session()
                val old = request(denied)
                assertEquals(ReadSessionReply.Closed, denied.receive(ReadSessionControl.next()))
                assertEquals(ReadOwnerDecision.Stale, denied.decide(old, true))
                assertEquals(emptyList(), granted)
                session().use { rejected ->
                    val pending = request(rejected)
                    assertContentEquals(byteArrayOf(0), assertIs<ReadSessionReply.FinalFrame>(assertIs<ReadOwnerDecision.Respond>(rejected.decide(pending, false)).reply).bytes)
                    assertEquals(emptyList(), granted)
                }
                session().use { approved ->
                    val pending = request(approved)
                    assertEquals(ReadOwnerDecision.Stale, approved.decide(old, true))
                    assertEquals(emptyList(), granted)
                    assertContentEquals(byteArrayOf(2), frame(assertIs<ReadOwnerDecision.Respond>(approved.decide(pending, true)).reply))
                    assertEquals(listOf("On", "Off"), states(snapshot(approved)))
                    repeat(3) { first.toggle() }
                    val progressed = snapshot(approved)
                    assertEquals(listOf("Off", "Off"), states(progressed))
                    assertEquals(listOf(1L, 4L), ordinals(progressed, 0))
                    assertEquals(listOf(1L), ordinals(progressed, 1))
                    granted[0].close()
                    first.toggle()
                    second.toggle()
                    assertEquals(listOf("On"), states(snapshot(approved)))
                    assertEquals(InspectorMetadataRead.Closed, granted[0].read())
                    approved.close()
                    assertEquals(ReadSessionReply.Closed, approved.receive(ReadSessionControl.next()))
                    assertEquals(InspectorMetadataRead.Closed, granted[1].read())
                }
                session().use { fresh ->
                    val pending = request(fresh)
                    assertEquals(ReadOwnerDecision.Stale, fresh.decide(old, true))
                    assertContentEquals(byteArrayOf(2), frame(assertIs<ReadOwnerDecision.Respond>(fresh.decide(pending, true)).reply))
                    val restarted = snapshot(fresh)
                    assertEquals(listOf("On", "On"), states(restarted))
                    assertEquals(listOf(1L), ordinals(restarted, 0))
                    assertEquals(listOf(1L), ordinals(restarted, 1))
                }
            } finally {
                first.store.closeAndJoin()
                second.store.closeAndJoin()
            }
        }

    @Test
    fun invalidNegotiationAndOversizedSnapshotNeverExposeDataOrLeakAnAttachment() {
        var releases = 0
        var grants = 0
        val nodes = (1..128).map { "node/$it/" + "x".repeat(112) }

        fun session() =
            metadataReadSession {
                grants++
                MetadataOwnerGrant.Granted(
                    OwnerApprovedMetadataGroup(
                        (1..8).map { index ->
                            val definition = InspectorMetadataDefinition("machine/$index", "def", "1", nodes.toSet(), 0)
                            var sent = false
                            OwnerApprovedMetadataAttachment(definition, poll = {
                                if (sent) {
                                    InspectorMetadataPoll.Drained(1)
                                } else {
                                    sent = true
                                    InspectorMetadataPoll.Ready(InspectorMetadataFrame(1, nodes, emptyList()))
                                }
                            }, release = { releases++ })
                        },
                    ),
                )
            }
        session().use { invalid ->
            assertContentEquals(byteArrayOf(0), assertIs<ReadSessionReply.FinalFrame>(invalid.receive(ReadSessionControl.encodeVersion(2))).bytes)
            assertEquals(0, grants)
        }
        session().use { oversized ->
            val pending = request(oversized)
            assertContentEquals(byteArrayOf(2), frame(assertIs<ReadOwnerDecision.Respond>(oversized.decide(pending, true)).reply))
            val closed = assertIs<ReadSessionReply.FinalFrame>(oversized.receive(ReadSessionControl.next())).bytes.decodeToString()
            assertEquals("closed", required(Json.parseToJsonElement(closed).jsonObject, "status").jsonPrimitive.content)
            assertFalse(closed.contains("machine/"))
            assertEquals(8, releases)
            assertEquals(ReadSessionReply.Closed, oversized.receive(ReadSessionControl.next()))
        }
        assertEquals(1, grants)
        assertEquals(8, releases)
    }

    private fun request(session: MetadataReadSession): MetadataReadRequest {
        assertContentEquals(byteArrayOf(1), frame(session.receive(ReadSessionControl.encodeVersion(METADATA_READ_VERSION))))
        return assertIs<ReadSessionConsent.Pending<MetadataReadRequest>>(session.pendingRequest).request
    }

    private fun snapshot(session: MetadataReadSession): JsonObject {
        val text = frame(session.receive(ReadSessionControl.next())).decodeToString()
        assertFalse(text.contains("PRIVATE-SESSION"))
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun frame(reply: ReadSessionReply): ByteArray = assertIs<ReadSessionReply.Frame>(reply).bytes

    private fun states(snapshot: JsonObject): List<String> =
        required(snapshot, "machines").jsonArray.map { machine ->
            val latest = required(machine.jsonObject, "frames").jsonArray.last().jsonObject
            required(latest, "active")
                .jsonArray
                .single()
                .jsonPrimitive.content
        }

    private fun ordinals(
        snapshot: JsonObject,
        index: Int,
    ): List<Long> = required(required(snapshot, "machines").jsonArray[index].jsonObject, "frames").jsonArray.map { required(it.jsonObject, "ordinal").jsonPrimitive.long }

    private fun required(
        value: JsonObject,
        key: String,
    ) = value.getValue(key)
}
