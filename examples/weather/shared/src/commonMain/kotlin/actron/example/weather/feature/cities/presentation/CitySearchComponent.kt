package actron.example.weather.feature.cities.presentation

import actron.compose.collectAsUiState
import actron.decompose.observeEvent
import actron.example.weather.core.component.BaseComponent
import actron.example.weather.core.component.BridgeEndpoint
import actron.statechart.machine.MachineStore
import actron.statechart.machine.UiActionMapper
import actron.statechart.machine.present
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.essenty.lifecycle.doOnDestroy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

class CitySearchComponent(
    componentContext: ComponentContext,
    endpoint: BridgeEndpoint<CitySearchEvent.CitySelected>,
    coroutineContext: CoroutineContext,
    store: MachineStore<CitySearchState, CitySearchAction, Unit, CitySearchEvent>,
    private val settingsAction: @Composable () -> Unit,
) : BaseComponent {
    private val scope = CoroutineScope(coroutineContext + SupervisorJob())
    private val presentation =
        store.present(
            stateMapper = { it.toUiState() },
            actionMapper = UiActionMapper<CitySearchIntent, CitySearchState, CitySearchAction> { event, state, dispatch -> dispatch(event.toAction(state)) },
        )
    val state: StateFlow<CitySearchUiState> = presentation.state

    init {
        componentContext.lifecycle.doOnDestroy { scope.cancel() }
        store.observeEvent(componentContext.lifecycle) { event ->
            when (event) {
                is CitySearchEvent.CitySelected -> scope.launch { endpoint.publish(event) }
            }
        }
    }

    fun onUiEvent(event: CitySearchIntent) = presentation.onUiEvent(event)

    @Composable
    override fun Render() {
        val uiState by state.collectAsUiState()
        CitySearchScreen(uiState = uiState, onIntent = ::onUiEvent, settingsAction = settingsAction)
    }
}
