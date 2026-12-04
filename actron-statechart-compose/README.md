# actron-statechart-compose

Use `CollectPendingEffects` for an effect that the UI should still handle after it leaves and
re-enters composition, such as a navigation request or confirmation dialog. The Store must
stay alive. Ordinary state rendering still uses [actron-compose](../actron-compose/README.md);
transient events still use `store.event`.

## Dependency

```kotlin
implementation("io.github.roman-n1:actron-statechart-compose:$actronVersion")
```

The module brings `actron-compose` and `actron-statechart` with it (`api` dependencies).
Targets: Android, iOS (arm64, simulator arm64), JVM, JS and Wasm (browser).
See [installation](../README.md#installation) for version selection and local checkout setup.
The names below are for a checkout or release containing the rename. On published
`1.0.0-beta.2` use the old names in [Migration](#migration).

## Quick start

At Store creation, pass `MailboxConfig` as the `mailbox` argument. Its `policy` selects
`EffectPolicy.Retained(...)` or `EffectPolicy.Latest(key)` for effects that should wait for
the UI. The default policy is transient. See [effect policies](../actron-statechart/README.md#effects-in-compose).

### Collect and acknowledge

```kotlin
import actron.statechart.compose.CollectPendingEffects
import actron.statechart.machine.pendingEffects

@Composable
fun ChatEffects(
    store: MachineStore<ChatContext, ChatAction, ChatCommand, ChatEffect>,
    navigator: Navigator,
    dialogs: ChatDialogs,
) {
    CollectPendingEffects(store.pendingEffects) { delivery ->
        when (val effect = delivery.event) {
            is ChatEffect.OpenThread -> navigator.open(effect.threadId)
            is ChatEffect.ConfirmDelete -> if (dialogs.confirm(effect)) {
                store.dispatch(ChatAction.DeleteConfirmed(effect.messageId))
            }
        }
        delivery.acknowledge()
    }
}
```

Use one collector per Store at the screen that owns it. The helper handles deliveries
sequentially, oldest first, while in composition. It does not acknowledge automatically.
If the screen leaves while a dialog is open, the handler is cancelled. An unacknowledged
delivery can reach the recreated screen with a higher attempt count. A throwing handler
releases its delivery and fails the composition like a throwing `LaunchedEffect`.

This is not exactly-once delivery. An external action can finish before the acknowledgement,
and the next collector may receive it again. Capacity, retry limits and the `Latest` policy
can discard effects. There is no process-death guarantee; persist a business intent and use
a stable business ID if an operation must survive process recreation.

## Migration

| Deprecated | Use instead |
|---|---|
| `EffectMailbox<E>` | `PendingEffects<E>` |
| `store.mailbox` | `store.pendingEffects` (import `actron.statechart.machine.pendingEffects`) |
| `MailboxEffect(...)` | `CollectPendingEffects(...)` (import `actron.statechart.compose.CollectPendingEffects`) |

This renames the public consumption API, not its delivery semantics. The `mailbox` constructor
argument, `MailboxConfig`, policies, delivery and checkpoint types keep their names. If your
artifact version predates the rename, use the names in the left column.

## Tests

The Compose tests exercise delivery before and during composition, acknowledgement,
cancellation and redelivery, retry exhaustion, replacement of the subscription source,
a throwing handler, and producer/collector races.
