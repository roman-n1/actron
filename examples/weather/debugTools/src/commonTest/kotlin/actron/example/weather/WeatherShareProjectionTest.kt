package actron.example.weather

import actron.core.InputAttribution
import actron.example.weather.app.debug.HistoryFileResult
import actron.example.weather.app.debug.SEARCH_RESPONSE_REVISION
import actron.example.weather.app.debug.WEATHER_SHARE_FILENAME
import actron.example.weather.app.debug.WeatherDisplay
import actron.example.weather.app.debug.WeatherHistory
import actron.example.weather.app.debug.WeatherRecording
import actron.example.weather.app.debug.WeatherRecordingViewer
import actron.example.weather.app.debug.WeatherShareDelivery
import actron.example.weather.app.debug.WeatherShareLevel
import actron.example.weather.app.debug.WeatherSharePreview
import actron.example.weather.app.debug.WeatherShareSender
import actron.example.weather.app.debug.isStrictWeatherProjection
import actron.example.weather.app.debug.toRecordingUiState
import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.core.mvi.RequestState
import actron.example.weather.feature.cities.data.LocalCitySearchRepository
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.presentation.CitySearchAction
import actron.example.weather.feature.cities.presentation.CitySearchControls
import actron.example.weather.feature.cities.presentation.CitySearchMachine
import actron.example.weather.feature.cities.presentation.CitySearchState
import actron.example.weather.feature.weather.domain.ForecastHour
import actron.example.weather.feature.weather.domain.HourlyForecast
import actron.example.weather.feature.weather.domain.WeatherReading
import actron.example.weather.feature.weather.presentation.WeatherContext
import actron.example.weather.feature.weatheradvice.presentation.WeatherAdvicePhase
import actron.observability.StoreInstanceId
import actron.statechart.machine.ActivationId
import actron.statechart.machine.CommandId
import actron.statechart.machine.DecisionOutcome
import actron.statechart.machine.EffectId
import actron.statechart.machine.EntryOutput
import actron.statechart.machine.ExecutorCheckpoint
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineTime
import actron.statechart.machine.MessageId
import actron.statechart.machine.SourceId
import actron.timetravel.HistoryDetails
import actron.timetravel.HistoryExportSettings
import actron.timetravel.StateField
import actron.timetravel.historyFields
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class WeatherShareProjectionTest {
    @Test
    fun aStrictImportCannotPretendToRecoverOmittedListShape() {
        val original = faultyWeatherPrivacyRecording()
        val strict = WeatherRecording.prepareShare(original)
        val raw = WeatherRecording.import(strict.bytes())
        assertFailsWith<IllegalArgumentException> { WeatherRecording.prepareShare(raw, WeatherShareLevel.CityAliases) }
        val files = RecordingTestFiles(HistoryFileResult.Opened("strict.json", strict.bytes()))
        val viewer = WeatherRecordingViewer()
        viewer.open(files)
        viewer.prepareShare(recordingHistory())
        val preview = assertIs<WeatherSharePreview.Open>(viewer.sharePreview)
        assertEquals(listOf(WeatherShareLevel.Strict), preview.levels)
        viewer.selectShareLevel(WeatherShareLevel.RetainCityNames)
        assertSame(preview, viewer.sharePreview)
        viewer.save(files)
        assertContentEquals(strict.bytes(), files.saved)
    }

    @Test
    fun actualWeatherGuardAndTypedObserverKeepARejectedResponseOutOfTheDisplay() {
        val history = WeatherHistory()
        val machine = CitySearchMachine.create(LocalCitySearchRepository)
        val checkpoint: ExecutorCheckpoint<CitySearchState, Unit> = ExecutorCheckpoint.initial(machine.initialSnapshot(CitySearchState.Loading(PRIVATE_BETA, 42)))
        val observer =
            history.observer(
                machine,
                checkpoint,
                { historyFields(Json.encodeToJsonElement(CitySearchState.serializer(), it)) },
                { WeatherDisplay.Search(it) },
            )
        val attribution = InputAttribution.Unattributed
        val start = MachineInput.Start(MachineTime.Zero)
        val initial = machine.decideExplained(checkpoint.snapshot, start)
        observer.onDecided(attribution, start, initial)
        observer.onCommitted(attribution, start, initial.decision)
        val stale = MachineInput.Dispatch(CitySearchAction.Found(41, listOf(CityOption(privateCityA))), MachineTime.Zero)
        val rejected = machine.decideExplained(initial.decision.snapshot, stale)
        val ignored = assertIs<DecisionOutcome.Ignored>(rejected.decision.outcome)
        observer.onDecided(attribution, stale, rejected)
        observer.onIgnored(attribution, stale, ignored.reason)
        val raw = WeatherRecording.snapshot(history)
        val last = raw.entries.last()
        assertEquals(
            "41",
            last.details.after
                .single { it.path == SEARCH_RESPONSE_REVISION }
                .value,
        )
        val prepared = WeatherRecording.prepareShare(raw, WeatherShareLevel.CityAliases)
        val shared = WeatherRecording.import(prepared.bytes()).entries.last()
        val state = assertIs<CitySearchState.Loading>(assertIs<WeatherDisplay.Search>(shared.snapshot.screen).state)
        val responseRevision =
            shared.details.after
                .single { it.path == SEARCH_RESPONSE_REVISION }
                .value
        assertFalse(responseRevision == state.revision.toString())
        assertFalse(PRIVATE_ALPHA in prepared.text)
        assertFalse(PRIVATE_BETA in prepared.text)
        assertEquals(raw.entries, WeatherRecording.snapshot(history).entries)
    }

    @Test
    fun observerCapturesTypedSearchResponsesFromEveryInputSourceWithoutLeakingFailures() {
        val found = CitySearchAction.Found(41, listOf(CityOption(privateCityA)))
        val failed = CitySearchAction.Failed(41, "private failure")
        val now = MachineTime.Zero
        val samples =
            listOf(
                MachineInput.Dispatch(found, now),
                MachineInput.CommandResult(CommandId(999), failed, now),
                MachineInput.BridgeReceived(MessageId(StoreInstanceId("peer"), EffectId(1)), found, now),
                MachineInput.External(SourceId("repository"), failed, now),
                MachineInput.EntryResult(ActivationId(999), EntryOutput.Dispatch(found), now),
                MachineInput.EntryResult(ActivationId(999), EntryOutput.Completed, now),
                MachineInput.Dispatch(CitySearchAction.Retry, now),
            )
        for ((index, sample) in samples.withIndex()) {
            val history = WeatherHistory()
            val machine = CitySearchMachine.create(LocalCitySearchRepository)
            val initial: ExecutorCheckpoint<CitySearchState, Unit> = ExecutorCheckpoint.initial(machine.initialSnapshot(CitySearchState.Loading(PRIVATE_BETA, 42)))
            val observer = history.observer(machine, initial, { historyFields(Json.encodeToJsonElement(CitySearchState.serializer(), it)) }, { WeatherDisplay.Search(it) })
            val attribution = InputAttribution.Unattributed
            val start = MachineInput.Start(now)
            val started = machine.decideExplained(initial.snapshot, start)
            observer.onDecided(attribution, start, started)
            observer.onCommitted(attribution, start, started.decision)
            val result = machine.decideExplained(started.decision.snapshot, sample)
            observer.onDecided(attribution, sample, result)
            when (val outcome = result.decision.outcome) {
                DecisionOutcome.Handled -> observer.onCommitted(attribution, sample, result.decision)
                is DecisionOutcome.Ignored -> observer.onIgnored(attribution, sample, outcome.reason)
                is DecisionOutcome.Failed -> observer.onFailed(attribution, sample, outcome.failure)
            }
            val raw = WeatherRecording.snapshot(history)
            val expected = if (index < 5) listOf("41") else emptyList()
            assertEquals(
                expected,
                raw.entries
                    .last()
                    .details.after
                    .filter { it.path == SEARCH_RESPONSE_REVISION }
                    .map { it.value },
            )
            assertFalse(WeatherRecording.prepareShare(raw, WeatherShareLevel.CityAliases).text.contains("private failure"))
        }
    }

    @Test
    fun explicitFileLevelsKeepOneFrozenSourceAndNeverEnableProtectedTransfer() =
        runTest {
            val history = recordingHistory()
            val raw = faultyWeatherPrivacyRecording()
            val files = RecordingTestFiles(HistoryFileResult.Opened("faulty.json", WeatherRecording.codec.encode(raw)))
            val viewer = WeatherRecordingViewer()
            viewer.open(files)
            viewer.prepareShare(history)
            val strict = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            val sends = mutableListOf<ByteArray>()
            val sender =
                WeatherShareSender {
                    sends += it
                    WeatherShareDelivery.Written
                }
            for (level in listOf(WeatherShareLevel.HiddenCities, WeatherShareLevel.CityAliases, WeatherShareLevel.RetainCityNames)) {
                viewer.selectShareLevel(level)
                val prepared = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
                val safe = WeatherRecording.import(prepared.bytes())
                val first = assertIs<WeatherDisplay.Search>(safe.entries[0].snapshot.screen).state
                val second = assertIs<WeatherDisplay.Search>(safe.entries[1].snapshot.screen).state
                val faulty = assertIs<CitySearchState.Success>(assertIs<WeatherDisplay.Search>(safe.entries[2].snapshot.screen).state)
                val last =
                    assertIs<WeatherDisplay.Weather>(
                        safe.entries
                            .last()
                            .snapshot.screen,
                    ).state
                assertEquals(3, faulty.results.size)
                assertEquals(faulty.results[0], faulty.results[2])
                assertFalse(faulty.results[0] == faulty.results[1])
                assertEquals(first.query, assertIs<WeatherDisplay.Search>(safe.entries[5].snapshot.screen).state.query)
                assertFalse(first.revision == second.revision)
                assertEquals(second.revision, faulty.revision)
                val response =
                    safe.entries[2]
                        .details.after
                        .single { it.path == SEARCH_RESPONSE_REVISION }
                assertEquals(first.revision.toString(), response.value)
                assertFalse(response.value == faulty.revision.toString())
                assertEquals(faulty.results.first().city, last.city)
                val text = prepared.text
                assertEquals(level == WeatherShareLevel.RetainCityNames, PRIVATE_ALPHA in text)
                assertEquals(level == WeatherShareLevel.RetainCityNames, PRIVATE_BETA in text)
                assertFalse(PRIVATE_TOKEN in text)
                assertFalse("Partial secret query" in text)
                assertFalse("12.345" in text)
                viewer.sendPrepared(prepared, sender)
                viewer.sendPrepared(strict, sender)
                assertTrue(sends.isEmpty())
                assertEquals(raw, viewer.imported.single().recording)
            }
            val chosen = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            viewer.save(files)
            assertContentEquals(chosen.bytes(), files.saved)
            assertEquals("Weather-RetainCityNames.actron.json", files.savedName)
        }

    @Test
    fun failedPrivacyProjectionCancelsThePreviewInsteadOfSavingUnfilteredData() {
        val raw = faultyWeatherPrivacyRecording()
        val template = raw.entries.first()
        val malformed = raw.copy(entries = listOf(template.copy(details = template.details.copy(before = List(513) { StateField("password", "UNIQUE-CREDENTIAL-$it") }))))
        val files = RecordingTestFiles(HistoryFileResult.Opened("too-many-credentials.json", WeatherRecording.codec.encode(malformed)))
        val viewer = WeatherRecordingViewer()
        viewer.selectShareLevel(WeatherShareLevel.CityAliases)
        assertEquals(WeatherSharePreview.Closed, viewer.sharePreview)
        viewer.open(files)
        viewer.prepareShare(recordingHistory())
        assertIs<WeatherSharePreview.Open>(viewer.sharePreview)
        viewer.selectShareLevel(WeatherShareLevel.CityAliases)
        assertEquals(WeatherSharePreview.Closed, viewer.sharePreview)
        assertEquals("Cannot prepare recording for sharing", viewer.message)
        viewer.save(files)
        assertTrue(files.saved.isEmpty())
        assertEquals(malformed, viewer.imported.single().recording)
    }

    @Test
    fun cityAliasesRespectAmbiguousNamesExactQueriesAndMoreThanTwentySixIdentities() {
        val raw = faultyWeatherPrivacyRecording()
        val template = raw.entries.first()
        val cities = (1..28).map { City(if (it <= 2) "Twin City" else "City name $it", it.toDouble(), -it.toDouble()) }
        val results = cities.map { CityOption(it) }
        val states =
            listOf(
                CitySearchState.Idle("", 0),
                CitySearchState.QueryChanged("Twin City", 2),
                CitySearchState.Debouncing("  CITY NAME 3  ", 3),
                CitySearchState.Loading("incomplete", 4),
                CitySearchState.Success("Twin City", 2, results),
                CitySearchState.Error("incomplete", 4, RequestFailure.Unavailable("private failure")),
            )
        val recording =
            raw.copy(
                entries =
                    states.mapIndexed { index, state ->
                        template.copy(
                            id = index + 1L,
                            snapshot = template.snapshot.copy(screen = WeatherDisplay.Search(state)),
                            details =
                                template.details.copy(before = listOf(StateField("revision", "not a revision"), StateField("notAllowed", "999")), after = listOf(StateField("revision", state.revision.toString()))),
                        )
                    },
            )
        val aliases = WeatherRecording.prepareShare(recording, WeatherShareLevel.CityAliases)
        val frames = WeatherRecording.import(aliases.bytes()).entries.map { assertIs<WeatherDisplay.Search>(it.snapshot.screen).state }
        assertEquals("", assertIs<CitySearchState.Idle>(frames[0]).query)
        val ambiguous = assertIs<CitySearchState.QueryChanged>(frames[1])
        assertEquals("Query 1", ambiguous.query)
        val normalized = assertIs<CitySearchState.Debouncing>(frames[2])
        val loading = assertIs<CitySearchState.Loading>(frames[3])
        val success = assertIs<CitySearchState.Success>(frames[4])
        assertEquals(ambiguous.query, success.query)
        assertEquals(ambiguous.revision, success.revision)
        assertEquals(normalized.query, success.results[2].city.name)
        assertEquals("City A", success.results[2].city.name)
        assertEquals("City B", success.results[0].city.name)
        assertEquals("City C", success.results[1].city.name)
        assertEquals("City AA", success.results[26].city.name)
        assertEquals("City AB", success.results[27].city.name)
        assertEquals(
            28,
            success.results
                .map { it.city }
                .distinct()
                .size,
        )
        assertEquals(
            0.0,
            success.results
                .first()
                .city.latitude,
        )
        assertEquals(
            2.0 / 1_000_000,
            success.results
                .first()
                .city.longitude,
        )
        assertEquals(loading.query, assertIs<CitySearchState.Error>(frames[5]).query)
        assertEquals(RequestFailure.Unavailable("Redacted"), assertIs<CitySearchState.Error>(frames[5]).cause)
        assertFalse("Twin City" in aliases.text)
        assertTrue(WeatherRecording.import(aliases.bytes()).entries.all { it.details.before.isEmpty() })
    }

    @Test
    fun cityNamesArePreservedOnlyWhenChosenAndForecastsShareSyntheticIdentity() {
        val raw = faultyWeatherPrivacyRecording()
        val weather = raw.entries.last()
        val thirdCity = City("Synthetic Gamma", 55.0, 66.0)
        val state =
            WeatherContext(
                city = privateCityA,
                current = RequestState.Success(WeatherReading(privateCityB, 42.125, 12.0, 3.0, 2, "private weather")),
                hourly = RequestState.Success(HourlyForecast(thirdCity, listOf(ForecastHour("private hour", 11.0, 3.0, 8)))),
            )
        val search = raw.entries.first()
        val recording =
            raw.copy(
                entries =
                    listOf(
                        search.copy(id = 1, snapshot = search.snapshot.copy(screen = WeatherDisplay.Search(CitySearchState.Loading(privateCityB.name, 1)))),
                        search.copy(id = 2, snapshot = search.snapshot.copy(screen = WeatherDisplay.Search(CitySearchState.Loading(thirdCity.name, 2)))),
                        weather.copy(id = 3, details = weather.details.copy(before = listOf(StateField("revision", "99"))), snapshot = weather.snapshot.copy(screen = WeatherDisplay.Weather(state))),
                        weather.copy(id = 4, snapshot = weather.snapshot.copy(screen = WeatherDisplay.Weather(state.copy(current = RequestState.Loading, hourly = RequestState.Idle)))),
                    ),
            )
        for (level in listOf(WeatherShareLevel.HiddenCities, WeatherShareLevel.CityAliases, WeatherShareLevel.RetainCityNames)) {
            val prepared = WeatherRecording.prepareShare(recording, level)
            assertEquals(level, prepared.level)
            assertEquals("Weather-${level.name}.actron.json", prepared.fileName)
            val result = WeatherRecording.import(prepared.bytes())
            assertEquals("Weather (${level.name})", result.metadata.projectName)
            val first =
                assertIs<WeatherDisplay.Weather>(
                    result.entries[2].snapshot.screen,
                ).state
            val current = assertIs<RequestState.Success<WeatherReading>>(first.current).value
            val hourly = assertIs<RequestState.Success<HourlyForecast>>(first.hourly).value
            assertFalse(first.city == hourly.city)
            assertFalse(first.city == current.city)
            assertFalse(current.city == hourly.city)
            val currentQuery = assertIs<WeatherDisplay.Search>(result.entries[0].snapshot.screen).state.query
            val hourlyQuery = assertIs<WeatherDisplay.Search>(result.entries[1].snapshot.screen).state.query
            if (level != WeatherShareLevel.HiddenCities) {
                assertEquals(current.city.name, currentQuery)
                assertEquals(hourly.city.name, hourlyQuery)
            }
            val expectedName =
                when (level) {
                    WeatherShareLevel.HiddenCities -> "Hidden city"
                    WeatherShareLevel.CityAliases -> "City C"
                    else -> PRIVATE_ALPHA
                }
            assertEquals(expectedName, first.city.name)
            assertEquals(0.0, current.temperature)
            assertTrue(hourly.hours.isEmpty())
            assertFalse("private weather" in prepared.text)
            assertFalse("private hour" in prepared.text)
            assertFalse("42.125" in prepared.text)
            val second =
                assertIs<WeatherDisplay.Weather>(
                    result.entries
                        .last()
                        .snapshot.screen,
                ).state
            assertEquals(RequestState.Loading, second.current)
            assertEquals(RequestState.Idle, second.hourly)
            assertTrue(result.entries.drop(2).all { it.details.input == "Redacted" && it.details.before.isEmpty() && it.details.after.isEmpty() })
        }
    }

    @Test
    fun aStrictMarkerAloneDoesNotProveTheArchiveWasActuallyRedacted() {
        val raw = faultyWeatherPrivacyRecording()
        val strict = WeatherRecording.import(WeatherRecording.prepareShare(raw).bytes())
        val falselyMarked = raw.copy(metadata = strict.metadata)
        val aliases = WeatherRecording.import(WeatherRecording.prepareShare(falselyMarked, WeatherShareLevel.CityAliases).bytes())
        val success = assertIs<CitySearchState.Success>(assertIs<WeatherDisplay.Search>(aliases.entries[2].snapshot.screen).state)
        assertEquals(3, success.results.size)
    }

    @Test
    fun incompatibleOrInvalidRecordingIsNotRecognizedAsStrict() {
        val raw = faultyWeatherPrivacyRecording()
        val strict = WeatherRecording.import(WeatherRecording.prepareShare(raw).bytes())
        assertTrue(isStrictWeatherProjection(strict))
        assertFalse(isStrictWeatherProjection(strict.copy(schema = "incompatible")))
        assertFalse(isStrictWeatherProjection(strict.copy(entries = listOf(strict.entries.first(), strict.entries.first()))))
    }

    @Test
    fun onlyStrictSuccessHidesTheMeaningOfAnEmptyListInTheReadOnlyDisplay() {
        val empty = CitySearchState.Success("", 0, emptyList())
        val hidden = empty.toRecordingUiState(strictProjection = true)
        val visible = empty.toRecordingUiState(strictProjection = false)
        val loading = CitySearchState.Loading("", 0).toRecordingUiState(strictProjection = true)
        val error = CitySearchState.Error("", 0, RequestFailure.Unavailable("Redacted")).toRecordingUiState(strictProjection = true)
        assertEquals(listOf("city-search-redacted"), hidden.messages.map { it.testTag })
        assertEquals(listOf("city-search-empty"), visible.messages.map { it.testTag })
        assertEquals(listOf("city-search-loading"), loading.messages.map { it.testTag })
        assertTrue(error.messages.isEmpty())
        assertTrue(error.errors.isNotEmpty())
        assertEquals(CitySearchControls.ReadOnly, hidden.controls)
    }

    @Test
    fun revisionAliasesAreIndependentForEachMachineInstance() {
        val raw = faultyWeatherPrivacyRecording()
        val initial = raw.entries.first()
        val duplicate = initial.copy(id = 2, machine = initial.machine.copy(id = initial.machine.id + 100))
        val recording = raw.copy(entries = listOf(initial, duplicate, initial.copy(id = 3)))
        val imported = WeatherRecording.import(WeatherRecording.prepareShare(recording, WeatherShareLevel.CityAliases).bytes())
        val revisions = imported.entries.map { assertIs<WeatherDisplay.Search>(it.snapshot.screen).state.revision }
        assertEquals(listOf(1L, 2L, 1L), revisions)
        assertEquals(listOf(1L, 2L, 1L), imported.entries.map { it.machine.id })
    }

    @Test
    fun selectedDiagnosticProjectionPreservesTheStaleResultSymptom() {
        val history = recordingHistory()
        val source = WeatherRecording.snapshot(history)
        val entry = source.entries.first()
        val cityA = City("Synthetic Alpha", 1.0, 2.0)
        val cityB = City("Synthetic Beta", 3.0, 4.0)
        val results = listOf(CityOption(cityA), CityOption(cityB), CityOption(cityA))
        val faulty =
            entry.copy(
                snapshot = entry.snapshot.copy(screen = WeatherDisplay.Search(CitySearchState.Success(cityB.name, 9, results))),
            )
        val bytes = WeatherRecording.prepareShare(source.copy(entries = listOf(faulty)), WeatherShareLevel.CityAliases).bytes()
        val imported = WeatherRecording.import(bytes)
        val screen =
            assertIs<WeatherDisplay.Search>(
                imported.entries
                    .single()
                    .snapshot.screen,
            )
        val success = assertIs<CitySearchState.Success>(screen.state)
        assertEquals(3, success.results.size)
        assertEquals(success.results.first(), success.results.last())
        assertFalse(success.results[0] == success.results[1])
        assertFalse(success.query.isBlank())
        assertFalse(cityA.name in bytes.decodeToString())
        assertFalse(cityB.name in bytes.decodeToString())
    }

    @Test
    fun onlyTheCurrentConfirmedPreviewCanBeSentAndReceivesExactlyThoseBytes() =
        runTest {
            val history = recordingHistory()
            val viewer = WeatherRecordingViewer()
            val writes = mutableListOf<ByteArray>()
            val sender =
                WeatherShareSender {
                    writes += it
                    WeatherShareDelivery.Written
                }
            viewer.prepareShare(history)
            val cancelled = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            viewer.cancelShare()
            viewer.prepareShare(history)
            val confirmed = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
            viewer.sendPrepared(cancelled, sender)
            assertTrue(writes.isEmpty())
            val latest =
                history.timeline.entries.value
                    .last()
            history.timeline.append(latest.machine, latest.branch, latest.details, latest.snapshot)
            viewer.sendPrepared(confirmed, sender)
            viewer.sendPrepared(confirmed, sender)
            assertContentEquals(confirmed.bytes(), writes.single())
            assertFalse(writes.single().decodeToString().contains("Москва"))
        }

    @Test
    fun livePreviewDoesNotSaveAndKeepsTheOriginalTimeline() {
        val history = recordingHistory()
        val files = RecordingTestFiles(HistoryFileResult.Cancelled)
        val viewer = WeatherRecordingViewer()
        val original = history.timeline.entries.value
        viewer.prepareShare(history)
        val preview = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
        assertTrue(files.saved.isEmpty())
        viewer.cancelShare()
        viewer.save(files)
        assertTrue(files.saved.isEmpty())

        viewer.prepareShare(history)
        assertContentEquals(preview.bytes(), assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared.bytes())
        val newest = original.last()
        history.timeline.append(newest.machine, newest.branch, newest.details, newest.snapshot)
        viewer.save(files)
        assertContentEquals(preview.bytes(), files.saved)
        assertEquals(WEATHER_SHARE_FILENAME, files.savedName)
        assertFalse(files.saved.decodeToString().contains("Москва"))
        assertEquals(
            original,
            history.timeline.entries.value
                .dropLast(1),
        )
        assertEquals(original.size + 1, history.timeline.entries.value.size)
    }

    @Test
    fun reExportUsesTheExactPreviewAndDropsNestedCanariesWithoutRewritingTheImport() {
        val canary = "SECRET-Weather-Адрес"
        val city = City(canary, 61.123456, -73.654321)
        val at = Instant.parse("2026-02-13T21:46:05Z")
        val entries = WeatherRecording.snapshot(recordingHistory(), at).entries
        val details =
            HistoryDetails(
                input = canary,
                source = canary,
                outcome = canary,
                before = listOf(StateField(canary, canary)),
                after = listOf(StateField(canary, canary)),
                operations = listOf(canary),
                explanation = canary,
            )
        val search =
            entries.first().copy(
                id = 42,
                branch = 19,
                at = at.toString(),
                machine = entries.first().machine.copy(id = 543, name = canary),
                details = details,
                snapshot = entries.first().snapshot.copy(screen = WeatherDisplay.Search(CitySearchState.Success(canary, 273, listOf(CityOption(city, canary))))),
            )
        val weather =
            entries.last().copy(
                id = 43,
                branch = 19,
                at = at.toString(),
                machine = entries.last().machine.copy(name = canary),
                details = details,
                snapshot =
                    entries.last().snapshot.copy(
                        screen =
                            WeatherDisplay.Weather(
                                WeatherContext(
                                    city,
                                    current = RequestState.Success(WeatherReading(city, 14.5522, 9.0, 3.0, 2, canary, canary)),
                                    hourly = RequestState.Success(HourlyForecast(city, listOf(ForecastHour(canary, 1.0, 3.0, 9)))),
                                    advice = WeatherAdvicePhase.Error(RequestFailure.Unavailable(canary)),
                                ),
                            ),
                    ),
            )
        val recording =
            WeatherRecording.snapshot(recordingHistory(), at).copy(
                entries = listOf(search, weather, search.copy(id = 44)),
                metadata = HistoryExportSettings(canary).metadata(at),
            )
        val files = RecordingTestFiles(HistoryFileResult.Opened("$canary.json", WeatherRecording.codec.encode(recording)))
        val viewer = WeatherRecordingViewer()
        viewer.open(files)
        val imported = viewer.imported.single()
        files.next = HistoryFileResult.Cancelled
        viewer.prepareShare(recordingHistory())
        val preview = assertIs<WeatherSharePreview.Open>(viewer.sharePreview).prepared
        assertTrue(files.saved.isEmpty())
        viewer.save(files)
        assertContentEquals(preview.bytes(), files.saved)
        assertEquals(WEATHER_SHARE_FILENAME, files.savedName)
        for (marker in listOf(canary, "61.123456", "-73.654321", "14.5522", at.toString())) {
            assertFalse(marker in files.saved.decodeToString(), "Leaked synthetic marker: $marker")
        }
        val safe = WeatherRecording.import(files.saved)
        assertEquals(listOf(1L, 2L, 3L), safe.entries.map { it.id })
        assertEquals(listOf(1L, 2L, 1L), safe.entries.map { it.machine.id })
        assertEquals(listOf(0L, 0L, 0L), safe.entries.map { it.branch })
        assertEquals(
            search.snapshot.active.toSet(),
            safe.entries
                .first()
                .snapshot.active
                .toSet(),
        )
        assertTrue(safe.entries.all { it.details.before.isEmpty() && it.details.explanation.isEmpty() })
        assertSame(imported, viewer.imported.single())
        assertEquals(recording, imported.recording)
    }
}
