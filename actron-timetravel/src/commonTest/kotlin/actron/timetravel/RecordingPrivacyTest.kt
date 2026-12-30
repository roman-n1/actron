package actron.timetravel

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class RecordingPrivacyTest {
    private val profile = HistoryDefinition("profile", "1", buildJsonObject {})
    private val search = HistoryDefinition("search", "1", buildJsonObject {})
    private val codec = HistoryRecordingCodec("synthetic.privacy/1", PhoneFrame.serializer(), definitions = listOf(profile, search))
    private val cityIdentity = RecordingIdentityNamespace<String>()

    @Test
    fun nineTypedPoliciesKeepTheDisplayShapeAndBlockCredentialsAtTheByteBoundary() {
        val source = source()
        val original = codec.encode(source)
        for (phone in PhoneDisclosure.entries) {
            for (city in CityDisclosure.entries) {
                val rule = rule(Policy(phone, city))
                val bytes = prepareFixture(source, mapOf(profile to rule, search to rule))
                val imported = codec.decode(bytes)
                assertEquals(source.entries.map { it.id }, imported.entries.map { it.id })
                val states = imported.entries.map { it.snapshot }
                val expectedPhone =
                    when (phone) {
                        PhoneDisclosure.Omit -> ""
                        PhoneDisclosure.Mask -> "•••• 42"
                        PhoneDisclosure.Retain -> PHONE
                    }
                assertEquals(expectedPhone, states.first().phone)
                val expectedCities =
                    when (city) {
                        CityDisclosure.Omit -> listOf("", "", "")
                        CityDisclosure.Alias -> listOf("City A", "City B", "City A")
                        CityDisclosure.Retain -> listOf(ALPHA, BETA, ALPHA)
                    }
                assertEquals(expectedCities, states[0].cities)
                assertEquals(listOf(expectedCities[1], expectedCities[0]), states[1].cities)
                assertEquals(expectedCities[0], states[2].cities.single())
                val text = bytes.decodeToString()
                assertEquals(phone == PhoneDisclosure.Retain, PHONE in text)
                assertEquals(city == CityDisclosure.Retain, ALPHA in text)
                assertEquals(city == CityDisclosure.Retain, BETA in text)
                assertNoCredentialMarkers(text)
                assertContentEquals(original, codec.encode(source))
                assertContentEquals(bytes, prepareFixture(source, mapOf(profile to rule, search to rule)))
            }
        }
    }

    @Test
    fun customMaskCanReplaceDigitsWithAnyApplicationChosenCharacter() {
        val raw = source()
        for (replacement in listOf('*', '#', 'X')) {
            val mask =
                RecordingPrivacyRule<PhoneFrame> { entry, _ ->
                    val phone =
                        entry.snapshot.phone
                            .map { digit -> if (digit.isDigit()) replacement else digit }
                            .joinToString("")
                    entry.copy(snapshot = entry.snapshot.copy(phone = phone))
                }
            val bytes = prepareFixture(raw, mapOf(profile to mask, search to mask))
            val expected = "+" + replacement.toString().repeat(PHONE.length - 1)
            assertTrue(codec.decode(bytes).entries.all { it.snapshot.phone == expected })
            assertFalse(PHONE in bytes.decodeToString())
            assertNoCredentialMarkers(bytes.decodeToString())
        }
        assertEquals(
            PHONE,
            raw.entries
                .first()
                .snapshot.phone,
        )
    }

    @Test
    fun legacyEmbeddedJsonAndQuotedAssignmentsCannotLeakDuplicatedCredentials() {
        val raw = source()
        val entry = raw.entries.first()
        val nested = "SYNTHETIC-LEGACY-SECRET"
        val quoted = "SYNTHETIC-LEGACY-QUOTED"
        val other = "  [1, 2, 3]"
        val details =
            entry.details.copy(
                before = listOf(StateField("payload", "   {\"API_KEY\":\"$nested\"}")),
                after = listOf(StateField("ordinaryJson", other)),
                operations = listOf("message: password=\"$quoted\"", "echo $nested", "echo $quoted"),
            )
        val legacy = raw.copy(entries = listOf(entry.copy(details = details)))
        val bytes = codec.prepareSharedRecording(codec.decode(codec.encode(legacy)))
        assertFalse(nested in bytes.decodeToString())
        assertFalse(quoted in bytes.decodeToString())
        assertEquals(
            other,
            codec
                .decode(bytes)
                .entries
                .single()
                .details.after
                .single()
                .value,
        )
    }

    @Test
    fun omittedConfigurationPreservesOrdinaryFieldsButFiltersNestedCredentials() {
        val source = source()
        val bytes = codec.prepareSharedRecording(source)
        val decoded = codec.decode(bytes)
        assertEquals(
            PHONE,
            decoded.entries
                .first()
                .snapshot.phone,
        )
        assertEquals(
            listOf(ALPHA, BETA, ALPHA),
            decoded.entries
                .first()
                .snapshot.cities,
        )
        assertNoCredentialMarkers(bytes.decodeToString())
        assertEquals(
            "profile",
            decoded.entries
                .first()
                .machine.stableId,
        )
    }

    @Test
    fun applicationRestrictionsAndMissingFeatureRulesAreIndependent() {
        val source = source()
        val local = rule(Policy(PhoneDisclosure.Retain, CityDisclosure.Alias))
        val bytes =
            codec.prepareSharedRecording(source, mapOf(profile to local)) { projected, _ ->
                // The application's exclusion is last and applies even to a machine with no feature rule.
                applicationAllowlist(projected.copy(entries = projected.entries.map { it.copy(snapshot = it.snapshot.copy(phone = "")) }))
            }
        val frames = codec.decode(bytes).entries.map { it.snapshot }
        assertTrue(frames.all { it.phone.isEmpty() })
        assertFalse(PHONE in bytes.decodeToString())
        assertEquals(listOf("City A", "City B", "City A"), frames[0].cities)
        assertEquals(listOf(BETA, ALPHA), frames[1].cities)
        assertNoCredentialMarkers(bytes.decodeToString())
    }

    @Test
    fun aliasesAreScopedToOneExportAndCannotRecoverOriginalValuesOnReshare() {
        val source = source()
        val rule = rule(Policy(PhoneDisclosure.Mask, CityDisclosure.Alias))
        val rules = mapOf(profile to rule, search to rule)
        val first = codec.decode(prepareFixture(source, rules))
        val secondSource = source.copy(entries = source.entries.map { it.copy(snapshot = it.snapshot.copy(cities = listOf("Different"))) })
        val second = codec.decode(prepareFixture(secondSource, rules))
        assertEquals(
            listOf("City A"),
            second.entries
                .first()
                .snapshot.cities,
        )
        val reshared = codec.prepareSharedRecording(first)
        assertFalse(ALPHA in reshared.decodeToString())
        assertFalse(PHONE in reshared.decodeToString())
        assertNoCredentialMarkers(reshared.decodeToString())
    }

    @Test
    fun globalMaskCannotBeWidenedByAFeatureAndFeatureOmitIsPreserved() {
        val raw = source()
        val rules =
            mapOf(
                profile to rule(Policy(PhoneDisclosure.Retain, CityDisclosure.Alias)),
                search to rule(Policy(PhoneDisclosure.Omit, CityDisclosure.Alias)),
            )
        val bytes =
            codec.prepareSharedRecording(raw, rules) { projected, _ ->
                applicationAllowlist(projected.copy(entries = projected.entries.map { it.copy(snapshot = it.snapshot.copy(phone = maskPhone(it.snapshot.phone))) }))
            }
        assertEquals(listOf("•••• 42", "", "•••• 42"), codec.decode(bytes).entries.map { it.snapshot.phone })
        assertFalse(PHONE in bytes.decodeToString())
    }

    @Test
    fun exportContextIsDiscardedEvenIfApplicationRetainsItsHandle() {
        val contexts = mutableListOf<RecordingPrivacyContext>()
        codec.prepareSharedRecording(source()) { raw, context ->
            contexts += context
            assertEquals(1L, context.index(cityIdentity, ALPHA))
            raw
        }
        assertFailsWith<IllegalStateException> { contexts.single().index(cityIdentity, BETA) }
    }

    @Test
    fun aRuleMutatingItsFreshDisplayCopyCannotModifyTheCapturedSource() {
        val definition = HistoryDefinition("mutable", "1", buildJsonObject {})
        val copyCodec = HistoryRecordingCodec("mutable", MutablePayload.serializer(), definitions = listOf(definition))
        val values = mutableListOf("Original")
        val raw =
            HistoryRecording(
                copyCodec.schema,
                listOf(HistoryRecord(1, HistoryMachine(1, "mutable", definition.id), 0, "1970-01-01T00:00:00Z", HistoryDetails("", "", "", emptyList(), emptyList()), MutablePayload(values))),
                HistoryRecordingMetadata("App", "1970-01-01T00:00:00Z"),
                definitions = copyCodec.definitions,
            )
        val bytes =
            copyCodec.prepareSharedRecording(
                raw,
                mapOf(
                    definition to
                        RecordingPrivacyRule { entry, _ ->
                            entry.snapshot.values[0] = "Synthetic"
                            entry
                        },
                ),
            )
        assertEquals(
            listOf("Synthetic"),
            copyCodec
                .decode(bytes)
                .entries
                .single()
                .snapshot.values,
        )
        assertEquals(listOf("Original"), values)
        assertEquals(
            listOf("Original"),
            raw.entries
                .single()
                .snapshot.values,
        )
    }

    @Test
    fun unsupportedCredentialTypeBlocksInsteadOfUsingTheOriginalBytes() {
        val unsupported = HistoryRecordingCodec("numeric", NumericCredential.serializer())
        val raw =
            HistoryRecording(
                unsupported.schema,
                listOf(HistoryRecord(1, HistoryMachine(1, "profile"), 0, "1970-01-01T00:00:00Z", HistoryDetails("", "", "", emptyList(), emptyList()), NumericCredential(12345))),
                HistoryRecordingMetadata("App", "1970-01-01T00:00:00Z"),
            )
        assertFailsWith<IllegalArgumentException> { unsupported.prepareSharedRecording(raw) }
    }

    @Test
    fun malformedPhoneMaskNeverReturnsTheOriginalOrShortValue() {
        for (phone in listOf("42", "1", "", "abc42", "+7+42", "1234")) {
            val source = source()
            val changed = source.copy(entries = source.entries.map { it.copy(snapshot = it.snapshot.copy(phone = phone)) })
            val rule = rule(Policy(PhoneDisclosure.Mask, CityDisclosure.Omit))
            val safe = codec.decode(prepareFixture(changed, mapOf(profile to rule, search to rule)))
            assertTrue(safe.entries.all { it.snapshot.phone.isEmpty() })
        }
    }

    @Test
    fun incompatibleDefinitionsUnknownMachinesAndThrownProjectionNeverProduceAFile() {
        val source = source()
        val wrong = profile.copy(version = "2")
        val alien = source.copy(entries = source.entries.map { it.copy(machine = it.machine.copy(stableId = "unknown")) })
        val error =
            assertFailsWith<IllegalArgumentException> {
                codec.prepareSharedRecording(source, mapOf(profile to RecordingPrivacyRule { _, _ -> error("PRIVATE-ERROR") }))
            }
        assertEquals("Recording privacy projection failed", error.message)
        assertFailsWith<IllegalArgumentException> { codec.prepareSharedRecording(source, mapOf(wrong to rule(Policy(PhoneDisclosure.Omit, CityDisclosure.Omit)))) }
        assertFailsWith<IllegalArgumentException> { codec.prepareSharedRecording(alien) }
        assertFailsWith<IllegalArgumentException> { codec.prepareSharedRecording(source.copy(schema = "wrong")) }
    }

    @Test
    fun credentialsCopiedFromSourceByAnExtensionStillCannotEscape() {
        val source = source()
        val bytes =
            codec.prepareSharedRecording(source) { value, _ ->
                value.copy(entries = value.entries.map { entry -> entry.copy(snapshot = entry.snapshot.copy(phone = entry.snapshot.credentials.apiKey)) })
            }
        val decoded = codec.decode(bytes)
        assertNoCredentialMarkers(bytes.decodeToString())
        assertTrue(decoded.entries.all { it.snapshot.phone != KEY })
    }

    @Test
    fun credentialKeysAreAlwaysMaskedEvenWithoutASecretValue() {
        val raw =
            jsonRecording(
                JsonObject(mapOf("password" to JsonPrimitive(""), "cookie" to JsonPrimitive(""), "plain" to JsonPrimitive(""))),
            )
        val entry =
            raw.entries.single().copy(
                details =
                    raw.entries
                        .single()
                        .details
                        .copy(before = listOf(StateField("account.token", ""))),
            )
        val result = jsonCodec.decode(jsonCodec.prepareSharedRecording(raw.copy(entries = listOf(entry)))).entries.single()
        assertEquals(
            "[credential removed]",
            result.snapshot
                .getValue("password")
                .jsonPrimitive.content,
        )
        assertEquals(
            "[credential removed]",
            result.snapshot
                .getValue("cookie")
                .jsonPrimitive.content,
        )
        assertEquals(
            "[credential removed]",
            result.details.before
                .single()
                .value,
        )
        assertEquals(
            "",
            result.snapshot
                .getValue("plain")
                .jsonPrimitive.content,
        )
    }

    @Test
    fun aSecretInAnObjectKeyOrInANonStringPrimitiveFailsClosed() {
        assertFailsWith<IllegalArgumentException> {
            jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(mapOf("password" to JsonPrimitive("KEY-123"), "KEY-123" to JsonPrimitive("ordinary")))))
        }
        assertFailsWith<IllegalArgumentException> {
            jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(mapOf("password" to JsonPrimitive("123456"), "ordinary" to JsonPrimitive(123456)))))
        }
        assertFailsWith<IllegalArgumentException> {
            jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(mapOf("password" to buildJsonObject {}))))
        }
        assertFailsWith<IllegalArgumentException> {
            jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(mapOf("password" to JsonPrimitive(123456)))))
        }
    }

    @Test
    fun sourceAndProjectionSecretsAreCollectedIndependently() {
        val source = jsonRecording(JsonObject(mapOf("password" to JsonPrimitive("ORIGINAL-SYNTHETIC"))))
        val filtered =
            jsonCodec
                .decode(
                    jsonCodec.prepareSharedRecording(source) { captured, _ ->
                        captured.copy(entries = captured.entries.map { it.copy(snapshot = JsonObject(mapOf("plain" to JsonPrimitive("ORIGINAL-SYNTHETIC"), "token" to JsonPrimitive("NEW-SYNTHETIC"), "copy" to JsonPrimitive("NEW-SYNTHETIC")))) })
                    },
                ).entries
                .single()
                .snapshot
        assertEquals("[credential removed]", filtered.getValue("plain").jsonPrimitive.content)
        assertEquals("[credential removed]", filtered.getValue("copy").jsonPrimitive.content)
        assertEquals("[credential removed]", filtered.getValue("token").jsonPrimitive.content)
    }

    @Test
    fun embeddedArraysObjectsQuotedSecretsAndAuthorizationCopiesAreFiltered() {
        val values =
            mapOf(
                "array" to JsonPrimitive("[{\"password\":\"\"}]"),
                "object" to JsonPrimitive("{\"token\":\"\"}"),
                "quoted" to JsonPrimitive("\"ordinary\""),
                "message" to JsonPrimitive("Bearer AUTH-COPY"),
                "authorizationCopy" to JsonPrimitive("AUTH-COPY"),
                "password" to JsonPrimitive("Bearer EMBEDDED-COPY"),
                "embeddedCopy" to JsonPrimitive("EMBEDDED-COPY"),
                "malformed" to JsonPrimitive("{not JSON"),
                "arraySecret" to JsonPrimitive("[{\"X-API.KEY\":\"ARRAY-COPY\"}]"),
                "arrayCopy" to JsonPrimitive("ARRAY-COPY"),
                "objectSecret" to JsonPrimitive("{\"X-API.KEY\":\"OBJECT-COPY\"}"),
                "objectCopy" to JsonPrimitive("OBJECT-COPY"),
                "escapedObject" to JsonPrimitive(JsonPrimitive("{\"X-API.KEY\":\"QUOTED-COPY\"}").toString()),
                "escapedCopy" to JsonPrimitive("QUOTED-COPY"),
            )
        val result =
            jsonCodec
                .decode(jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(values))))
                .entries
                .single()
                .snapshot
        assertEquals("[{\"password\":\"[credential removed]\"}]", result.getValue("array").jsonPrimitive.content)
        assertEquals("{\"token\":\"[credential removed]\"}", result.getValue("object").jsonPrimitive.content)
        for (key in listOf("message", "authorizationCopy", "password", "embeddedCopy", "arrayCopy", "objectCopy", "escapedCopy")) {
            assertEquals("[credential removed]", result.getValue(key).jsonPrimitive.content)
        }
        for (key in listOf("quoted", "malformed")) assertEquals(values[key], result[key])
    }

    @Test
    fun embeddedJsonDepthLimitHonorsEscapesAndClosedSiblings() {
        val safe = "[".repeat(64) + "0" + "]".repeat(64)
        val deep = "[".repeat(65) + "0" + "]".repeat(65)
        val siblings = List(70) { "[0]" }.joinToString(prefix = "[", postfix = "]")
        val literal = JsonPrimitive("\"" + "[".repeat(70) + "\\").toString()
        for (value in listOf(safe, siblings, literal, "ordinary text ${"[".repeat(65)}")) {
            val snapshot = JsonObject(mapOf("plain" to JsonPrimitive(value)))
            assertEquals(
                snapshot,
                jsonCodec
                    .decode(jsonCodec.prepareSharedRecording(jsonRecording(snapshot)))
                    .entries
                    .single()
                    .snapshot,
            )
        }
        for (tooDeep in listOf(deep, "[\"text\",$deep]")) {
            assertFailsWith<IllegalArgumentException> {
                jsonCodec.prepareSharedRecording(jsonRecording(JsonObject(mapOf("plain" to JsonPrimitive(tooDeep)))))
            }
        }
    }

    @Test
    fun credentialCardinalityLimitIncludesExactBoundaryAndIgnoresEmptyMarkers() {
        fun fixture(count: Int): HistoryRecording<JsonObject> =
            jsonRecording(
                JsonObject(
                    mapOf(
                        "entries" to kotlinx.serialization.json.JsonArray((1..count).map { JsonObject(mapOf("password" to JsonPrimitive("CREDENTIAL-$it-UNIQUE"))) }),
                        "empty" to JsonPrimitive(""),
                        "token" to JsonPrimitive("[credential removed]"),
                    ),
                ),
            )
        val allowed = jsonCodec.prepareSharedRecording(fixture(512)).decodeToString()
        assertFalse("CREDENTIAL-" in allowed)
        assertFailsWith<IllegalArgumentException> { jsonCodec.prepareSharedRecording(fixture(513)) }
    }

    @Test
    fun invalidDefinitionAndProjectedMachineAreRejectedButDefinitionlessArchiveIsSupported() {
        val raw = source()
        val duplicate = HistoryRecordingCodec(codec.schema, PhoneFrame.serializer(), definitions = listOf(profile, profile, search))
        assertFailsWith<IllegalArgumentException> { duplicate.prepareSharedRecording(raw.copy(definitions = duplicate.definitions)) }
        assertFailsWith<IllegalArgumentException> {
            codec.prepareSharedRecording(raw) { recording, _ ->
                recording.copy(entries = recording.entries.map { it.copy(machine = it.machine.copy(stableId = "unknown")) })
            }
        }
        var projectionInvoked = false
        val alien = raw.copy(entries = raw.entries.map { it.copy(machine = it.machine.copy(stableId = "unknown")) })
        assertFailsWith<IllegalArgumentException> {
            codec.prepareSharedRecording(alien) { _, _ ->
                projectionInvoked = true
                raw
            }
        }
        assertFalse(projectionInvoked)
        assertEquals(
            "other",
            jsonCodec
                .decode(jsonCodec.prepareSharedRecording(jsonRecording(buildJsonObject {})))
                .entries
                .single()
                .machine.stableId,
        )
    }

    private val jsonCodec = HistoryRecordingCodec("privacy-json", JsonObject.serializer())

    private fun jsonRecording(snapshot: JsonObject): HistoryRecording<JsonObject> =
        HistoryRecording(
            jsonCodec.schema,
            listOf(HistoryRecord(1, HistoryMachine(1, "Example", "other"), 0, "1970-01-01T00:00:00Z", HistoryDetails("", "", "", emptyList(), emptyList()), snapshot)),
            HistoryRecordingMetadata("Example", "1970-01-01T00:00:00Z"),
        )

    private fun prepareFixture(
        source: HistoryRecording<PhoneFrame>,
        rules: Map<HistoryDefinition, RecordingPrivacyRule<PhoneFrame>>,
    ): ByteArray = codec.prepareSharedRecording(source, rules) { projected, _ -> applicationAllowlist(projected) }

    private fun applicationAllowlist(projected: HistoryRecording<PhoneFrame>): HistoryRecording<PhoneFrame> =
        projected.copy(
            metadata = HistoryRecordingMetadata("App", Instant.fromEpochMilliseconds(0).toString()),
            entries =
                projected.entries.map { row ->
                    row.copy(
                        machine = row.machine.copy(name = "Screen ${row.machine.id}"),
                        details =
                            HistoryDetails(
                                input = "Display",
                                source = "Read only",
                                outcome = "Recorded",
                                before = emptyList(),
                                after = listOf(StateField("phone", row.snapshot.phone)) + row.snapshot.cities.map { StateField("city", it) },
                            ),
                    )
                },
        )

    private fun assertNoCredentialMarkers(text: String) {
        for (marker in listOf(KEY, PASSWORD, TOKEN, BEARER)) assertFalse(marker in text, "Leaked synthetic credential: $marker")
    }

    private fun rule(policy: Policy): RecordingPrivacyRule<PhoneFrame> =
        RecordingPrivacyRule { entry, context ->
            val snapshot = entry.snapshot
            val phone =
                when (policy.phone) {
                    PhoneDisclosure.Omit -> ""
                    PhoneDisclosure.Mask -> maskPhone(snapshot.phone)
                    PhoneDisclosure.Retain -> snapshot.phone
                }
            val cities =
                snapshot.cities.map { city ->
                    when (policy.city) {
                        CityDisclosure.Omit -> ""
                        CityDisclosure.Alias -> "City ${('A'.code + context.index(cityIdentity, city).toInt() - 1).toChar()}"
                        CityDisclosure.Retain -> city
                    }
                }
            entry.copy(snapshot = snapshot.copy(phone = phone, cities = cities))
        }

    private fun maskPhone(input: String): String {
        val bare = input.removePrefix("+")
        if (bare.length < 5 || bare.any { it !in '0'..'9' }) return ""
        return "•••• ${bare.takeLast(2)}"
    }

    private fun source(): HistoryRecording<PhoneFrame> {
        val details =
            HistoryDetails(
                "Bearer $BEARER $PHONE",
                "Action $ALPHA",
                "Handled $BETA",
                listOf(StateField("account.password", "\"$PASSWORD\""), StateField("phone", PHONE)),
                listOf(StateField("account.token", TOKEN), StateField("city", ALPHA)),
                operations = listOf("received $PASSWORD", "$PHONE $ALPHA"),
                explanation = "key=$KEY $BETA",
            )
        val frame = PhoneFrame(PHONE, listOf(ALPHA, BETA, ALPHA), Credentials(KEY))
        val at = Instant.fromEpochMilliseconds(0).toString()
        return HistoryRecording(
            codec.schema,
            listOf(
                HistoryRecord(1, HistoryMachine(1, "profile $TOKEN $PHONE", profile.id), 0, at, details, frame),
                HistoryRecord(2, HistoryMachine(2, "search", search.id), 0, at, details, frame.copy(cities = listOf(BETA, ALPHA))),
                HistoryRecord(3, HistoryMachine(3, "other profile", profile.id), 0, at, details, frame.copy(cities = listOf(ALPHA))),
            ),
            HistoryRecordingMetadata("App $KEY $PHONE $ALPHA", at),
            definitions = codec.definitions,
        )
    }

    @Serializable
    private data class PhoneFrame(
        val phone: String,
        val cities: List<String>,
        val credentials: Credentials,
    )

    @Serializable
    private data class MutablePayload(
        val values: MutableList<String>,
    )

    @Serializable
    private data class NumericCredential(
        val token: Int,
    )

    @Serializable
    private data class Credentials(
        val apiKey: String,
    )

    private enum class PhoneDisclosure { Omit, Mask, Retain }

    private enum class CityDisclosure { Omit, Alias, Retain }

    private data class Policy(
        val phone: PhoneDisclosure,
        val city: CityDisclosure,
    )

    private companion object {
        const val PHONE = "+10000000042"
        const val ALPHA = "Synthetic Alpha"
        const val BETA = "Synthetic Beta"
        const val KEY = "PRIVATE-KEY-111"
        const val PASSWORD = "PRIVATE-PASSWORD-222"
        const val TOKEN = "PRIVATE-TOKEN-333"
        const val BEARER = "PRIVATE-BEARER-444"
    }
}
