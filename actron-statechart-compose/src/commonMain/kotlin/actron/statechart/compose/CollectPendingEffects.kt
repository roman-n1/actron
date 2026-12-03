package actron.statechart.compose

import actron.core.Event
import actron.statechart.machine.Delivery
import actron.statechart.machine.PendingEffects
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState

/**
 * Collects [effects] while this composition is present. [block] handles each [Delivery]
 * sequentially, oldest first. Acknowledge it after the UI handles it; this helper does not
 * acknowledge automatically. Unacknowledged effects can be redelivered after the composition
 * leaves, while the Store is alive and the retry policy permits it.
 *
 * Use one collector at the screen that owns the Store. Updating [block] does not restart
 * suspended handling. Replacing [effects] cancels the old subscription.
 *
 * ```kotlin
 * CollectPendingEffects(store.pendingEffects) { delivery ->
 *     handle(delivery.event)
 *     delivery.acknowledge()
 * }
 * ```
 */
@Composable
fun <E : Event> CollectPendingEffects(
    effects: PendingEffects<E>,
    block: suspend (Delivery<E>) -> Unit,
) {
    val currentBlock = rememberUpdatedState(block)
    LaunchedEffect(effects) {
        effects.subscribe().collect { delivery -> currentBlock.value(delivery) }
    }
}
