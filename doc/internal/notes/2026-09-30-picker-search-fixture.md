# Contact-picker search fixture

[`AddressBookSearchMachine`](../../../actron-statechart/src/commonTest/kotlin/actron/statechart/example/picker/AddressBookSearchMachine.kt)
is a self-contained example of debounced search, latest-wins commands, a parallel group loader,
and selection updates without leaving Results. It also demonstrates typed navigation effects
and keeps the display projection separate from the machine.

[`AddressBookSearchPilotTest`](../../../actron-statechart/src/commonTest/kotlin/actron/statechart/example/picker/AddressBookSearchPilotTest.kt)
runs the scenarios of the handoff §13 on a `MachineStore` with a test clock and a fake
repository: fast typing searches once with the last query; a slow answer to an old query never
reaches the screen; closing during a request cancels it and commits nothing; selection updates
the context without leaving `Results` or touching the search; a group change re-searches at
once but only remembers the group while idle; a short query clears the results and an address
suggests a guest; a failed search shows an error and `Retry` searches again; groups load on
start; two tabs of the same screen are independent and share one journal in which, under the
production payload policy, no query or contact text appears.

Two things the pilot needed from the machine and now exist: action handlers (`onAction`) for
context-only updates, and the executor's `CommandAbandoned` for superseded commands.
