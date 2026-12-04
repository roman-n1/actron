package actron.statechart.compose

import actron.core.Event
import actron.statechart.machine.Delivery
import actron.statechart.machine.EffectMailbox
import androidx.compose.runtime.Composable

/** Compatibility entry point. New code should use [CollectPendingEffects]. */
@Deprecated(
    message = "Use CollectPendingEffects.",
    replaceWith = ReplaceWith("CollectPendingEffects(mailbox, block)", "actron.statechart.compose.CollectPendingEffects"),
)
@Composable
fun <E : Event> MailboxEffect(
    mailbox: EffectMailbox<E>,
    block: suspend (Delivery<E>) -> Unit,
) = CollectPendingEffects(mailbox, block)
