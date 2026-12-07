package actron.example.weather.feature.cities.presentation

import actron.core.Action
import actron.core.Event
import actron.example.weather.core.domain.City
import actron.example.weather.core.mvi.RequestFailure
import actron.example.weather.core.mvi.requestAction
import actron.example.weather.feature.cities.domain.CityOption
import actron.example.weather.feature.cities.domain.CitySearchRepository
import actron.statechart.StateId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.ScreenMachine
import actron.statechart.machine.screenMachine
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds

@Serializable
sealed interface CitySearchState {
    val query: String
    val revision: Long

    @Serializable
    data class Idle(
        override val query: String = "",
        override val revision: Long = 0,
    ) : CitySearchState

    @Serializable
    data class QueryChanged(
        override val query: String,
        override val revision: Long,
    ) : CitySearchState

    @Serializable
    data class Debouncing(
        override val query: String,
        override val revision: Long,
    ) : CitySearchState

    @Serializable
    data class Loading(
        override val query: String,
        override val revision: Long,
    ) : CitySearchState

    @Serializable
    data class Success(
        override val query: String,
        override val revision: Long,
        val results: List<CityOption>,
    ) : CitySearchState

    @Serializable
    data class Error(
        override val query: String,
        override val revision: Long,
        val cause: RequestFailure,
    ) : CitySearchState
}

@Serializable
sealed interface CitySearchAction : Action {
    @Serializable data class SelectCity(
        val city: City,
    ) : CitySearchAction

    @Serializable
    data class ChangeQuery(
        val query: String,
    ) : CitySearchAction

    @Serializable
    data object Retry : CitySearchAction

    @Serializable
    data class Found(
        val revision: Long,
        val results: List<CityOption>,
    ) : CitySearchAction

    @Serializable
    data class Failed(
        val revision: Long,
        val message: String,
    ) : CitySearchAction
}

@Serializable
sealed interface CitySearchEvent : Event {
    @Serializable data class CitySelected(
        val city: City,
    ) : CitySearchEvent
}

/** Declared transitions share one graph with execution, guards and activation-owned timers. */
object CitySearchMachine {
    fun create(repository: CitySearchRepository): ScreenMachine<CitySearchState, CitySearchAction, CitySearchEvent> =
        screenMachine(
            id = DefinitionId(value = "city-search"),
            // Named guards change the graph recorded by the previous definition.
            version = DefinitionVersion(value = "19"),
            initial = CitySearchState.Idle(),
        ) {
            onEvent<CitySearchAction.SelectCity> { _, action -> CitySearchEvent.CitySelected(action.city) }
            // Keep the previous inferred IDs so shrinker renames do not affect saved nodes.
            state<CitySearchState.Idle>(id = StateId("Idle")) {
                on<CitySearchAction.ChangeQuery> {
                    target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
                }
            }
            state<CitySearchState.QueryChanged>(id = StateId("QueryChanged")) {
                always {
                    guard { state.query.isBlank() }
                    target { CitySearchState.Idle(query = state.query, revision = state.revision) }
                }
                always { target { CitySearchState.Debouncing(query = state.query, revision = state.revision) } }
            }
            state<CitySearchState.Debouncing>(id = StateId("Debouncing")) {
                on<CitySearchAction.ChangeQuery> {
                    target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
                }
                after(350.milliseconds) { target { CitySearchState.Loading(query = state.query, revision = state.revision) } }
            }
            state<CitySearchState.Loading>(id = StateId("Loading")) {
                on<CitySearchAction.ChangeQuery> {
                    target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
                }
                onEnter {
                    val result =
                        requestAction<CitySearchAction>(onFailure = { CitySearchAction.Failed(state.revision, "Could not load cities. Try again.") }) {
                            CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
                        }
                    dispatch(result)
                }
                on<CitySearchAction.Found> {
                    guard("search-found-revision", "Results belong to an older search") { action -> action.revision == state.revision }
                    target { action -> CitySearchState.Success(state.query, state.revision, results = action.results) }
                }
                on<CitySearchAction.Failed> {
                    guard("search-failed-revision", "Failure belongs to an older search") { action -> action.revision == state.revision }
                    target { action -> CitySearchState.Error(state.query, state.revision, cause = RequestFailure.Unavailable(message = action.message)) }
                }
            }
            state<CitySearchState.Success>(id = StateId("Success")) {
                on<CitySearchAction.ChangeQuery> {
                    target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
                }
            }
            state<CitySearchState.Error>(id = StateId("Error")) {
                on<CitySearchAction.ChangeQuery> {
                    target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
                }
                on<CitySearchAction.Retry> {
                    target { CitySearchState.QueryChanged(query = state.query, revision = state.revision + 1) }
                }
            }
        }
}
