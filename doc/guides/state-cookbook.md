# State modeling cookbook

Use one owner for each fact. Put the data a machine needs to make its **next
decision** in its immutable context. Let the screen combine that context with
data owned elsewhere. Moving an entire ViewModel into a machine usually moves
the duplication too.

## Select recipients from a paged list

**Scenario:** select chat A, search for chat B, select it, then forward messages
to both. A does not have to be in the loaded pages when you press Send.

| Fact | Owner |
| --- | --- |
| Committed search/filter, chosen chat IDs, and forwarding phase | Actron |
| Loaded pages, placeholders, cursor, scroll-driven loading and page errors | Paging |
| Selection count, checked rows and whether the send button is enabled | Derived from machine context |
| Scroll position and focus | Screen |
| Recipient eligibility and durable delivery outcome | Application service or backend |

Keep the `Flow<PagingData<Chat>>` in the screen component or ViewModel, not in
`MachineSnapshot.context` or its saved state. Expose it alongside the
machine's presentation state. Project only the query/filter before switching
Paging sources. Use the same filter value type in the adapter and the machine;
don't introduce a second mutable query.

In the screen owner (integration excerpt; `repository.pager(query)` is
application code):

```kotlin
val chats: Flow<PagingData<Chat>> =
    store.state
        .map { it.context.query }
        .distinctUntilChanged()
        .flatMapLatest { query -> repository.pager(query).flow }
        .cachedIn(screenScope)
```

Here `context.query` is a read-only projection of the effective filter,
available across the screen's phases; phases that don't change it keep the same
filter. See AndroidX's [Pager API](https://developer.android.com/reference/kotlin/androidx/paging/Pager)
and the [Paging API reference for cachedIn](https://developer.android.com/reference/kotlin/androidx/paging/package-summary).
Use the actual scope of the screen owner. Do not construct a Pager inside
the row, or rebuild it after a selection change.

For a loaded chat, the UI derives `checked = chat.id in selectedChatIds` and
dispatches `ToggleChat(chat.id)`. A placeholder cannot be selected. Filtering,
refreshing or unloading a page does not itself deselect a chat. If your product
instead clears selection on a particular filter change, express that as a
machine rule, not a side effect of which rows Paging happens to show.

A click on a page's retry button goes to Paging. A click on **Retry forwarding**
goes to Actron. A failed next page is not a failed send. On Send, capture the
chosen IDs and message IDs in the operation passed to the handler; don't read
loaded rows when sending. The handler validates recipients with the application
service and returns typed outcomes keyed by recipient. If only B failed, retry
B, not A. If the result is uncertain, reconcile with the backend or reuse its
idempotency key before resending. A timeout alone does not establish that the
write didn't happen. Never blindly restart an irreversible write on restore.

## Minimize the state space

Use [actron-minimize](../../skills/actron-minimize/SKILL.md) for a review of reachable phases,
behavioral equivalence, hierarchy, orthogonal regions and finite verification abstractions.
Count control modes separately from data values. Two states can render the same screen yet
need different decisions after the next input. Keep those domain distinctions; only collapse
the presentation when that is all its contract requires.

## Make invalid combinations unrepresentable

Replace independent flags such as `isSending`, `isDone` and `sendError` with
phases. Use fields that can actually exist in each phase:

| Phase | Data and allowed events |
| --- | --- |
| `Picking` | Selected IDs, possibly empty. Accept `ToggleChat` and filter changes; accept `Send` only if a batch can be formed. |
| `Sending` | A frozen, nonempty batch. Ignore another `Send`; accept outcomes only for the active attempt. |
| `NeedsRetry` | A nonempty set of recipients that can be retried, plus the operation identity. Never include a confirmed success in that set. |
| `Sent` | A completed result; no pending send or retry. |

In the `screenMachine` DSL, the Send transition belongs to the phase that
accepts it. This excerpt uses application-defined types and
`ForwardBatch.capture`, which copies the selected IDs and validates the batch:

```kotlin
state<ForwardState.Picking>(id = StateId("picking")) {
    on<ForwardAction.Send> {
        guard("has-recipients") { state.selectedChatIds.isNotEmpty() }
        target { action ->
            ForwardState.Sending(state.query, ForwardBatch.capture(state.selectedChatIds, action))
        }
    }
}
```

A nonempty batch is a value invariant. Enforce it at construction as well as
in the machine's guard. Keep counts and button state derived, not as separate
fields. A sealed phase model prevents combinations such as “sending and done”;
it does **not** prove that every declared phase is reachable. Check the actual
transitions, their guards and ignored events with scenarios. See the
[absence policy](absence-policy.md) for Actron's conventions.

### Audit reachability before changing the types

| Finding | Evidence | What to model or test |
| --- | --- | --- |
| Reachable phase | In the article's list reducer: Load, Failed, Retry, Loaded. The last event reaches Success. | Preserve this path as a positive test. |
| Forbidden direct transition | From Error, Loaded alone is ignored. Success can still be reached after Retry and a fresh result. | Test the ignored input; don't remove Success. |
| Invalid combination | A completed forward cannot also have recipients pending retry. Every terminal transition must account for the original batch. | Separate Sent from NeedsRetry and require a nonempty retry set. Validate old saved data at the boundary. |
| Not established | A bounded run never exercised a restored state, or an externally supplied outcome is unknown. | Keep the distinction explicit and test that entry path. No coverage gap proves unreachability. |

When calling a phase unreachable, check all legal starting points, including
restore and incoming actions from other machines. Name the guard or invariant
that excludes it; if results depend on uninspected Kotlin rules or external
inputs, report the remaining uncertainty instead of simplifying the graph.

## Move one feature to Actron

Start by recovering the behavior already implicit in the old code. In
[Roman’s reducer walkthrough](https://habr.com/ru/articles/1120688/), branches in nested `when`
expressions become a table of source state, input, and target state. Apply the same
method to callbacks and coroutine results in a component: note the conditions that
allow each write. Record ignored inputs and no-state-change effects separately;
not every branch is a transition, and a branch can do work without changing a value.

1. **Inventory writers and readers.** For each field or flow, ask what decision
   reads it, who writes it, and how long it must live. Mark derived values;
   remove duplicate writable representations.
2. **Choose one user story.** For forwarding, move selection and Send into
   `screenMachine` first. Leave the existing Pager, repositories, navigation
   and screen owner in place. The ViewModel or Decompose component remains the
   lifecycle adapter, not a second reducer. For Decompose, keep child identity
   and navigation in the parent and don't retain a handler that captures a
   transient component. See [the Decompose guide](../../actron-decompose/README.md).
   In Weather, [CitySearchComponent](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchComponent.kt)
   maps Store state and events to the screen and bridge; the debounce and
   request rules live in CitySearchMachine.
3. **Name phases and input events.** Keep guards pure; let typed commands or
   entry work call injected repositories and return typed outcomes. Establish
   how a response is matched to its operation or attempt before accepting it.
4. **Test both sides separately.** Use [Actron's testing skill](../../skills/actron-test/SKILL.md)
   for decisions and commands. Test Paging, or any replacement list source, at
   the adapter boundary. Preserve the existing lifecycle and restore policy
   until you explicitly decide what to persist.

For a file-by-file plan or an implementation of the first slice, ask your agent
for [actron-migrate](../../skills/actron-migrate/SKILL.md).

Start with these checks:

- No recipients → Send is ignored and issues no command.
- Select A, hide or unload A, select B → the captured send contains both IDs.
- Toggle selection → no new Pager; change the effective filter → a new one.
- Tap Send again during Sending → no second operation.
- A succeeds, B fails → Retry targets B only. A stale completion from a
  previous attempt must not alter the new one.

The [executable forwarding scenario](../../actron-statechart/src/commonTest/kotlin/actron/statechart/machine/PagedForwardingCookbookTest.kt) exercises a real
MachineStore with a synthetic page source, captured recipients and message IDs,
duplicate Send, partial retry and late responses. No Pager is stored in the
machine. It verifies the business rules, not Android Paging behavior.

Neither Paging nor any other Android dependency is required by these machine
tests. For a live Actron example of matching an asynchronous result to the
current input, see [City Search's revision guard](../../examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt#L137).
