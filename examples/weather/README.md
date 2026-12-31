# Weather

A Compose Multiplatform example of Actron with live city search and weather from
[Open-Meteo](https://open-meteo.com/) (no API key). Search shows a debounced, cancellable
request; the weather screen shows how independently running machines share a screen.

## Run

From the repository root:

```sh
./gradlew :weather:desktopApp:run
./gradlew :weather:webApp:wasmJsBrowserDevelopmentRun
./gradlew :weather:webApp:jsBrowserDevelopmentRun
./gradlew :weather:androidApp:assembleDebug
```

For iOS, open [the Xcode project](iosApp/iosApp.xcodeproj), select the `iosApp` scheme and
run on an arm64 simulator (iOS 18.5+). Set `TEAM_ID` in
[`Config.xcconfig`](iosApp/Configuration/Config.xcconfig) for a physical device.

## Explore Actron in Weather

The ordinary app uses real Open-Meteo data (no API key). For a fast, reproducible
first run, use the synthetic commands and tests below; the two modes deliberately
do not pretend to be the same thing.

| Try this | What Actron demonstrates |
|---|---|
| Search for Rome, then change the query before a result returns | Typed `screenMachine`, `always`, `after`, `onEnter` work ownership, revision guards, stale-result rejection |
| Select a city; refresh its forecast, retry a failed child or dismiss advice when available | Independent `MachineStore` instances, `MachineGroup` typed routes, derived screen projection and child-specific lifetimes |
| Enter the weather screen, then Back; restore a saved Android task | Typed navigation events, optional Decompose integration, retained/session machines and checkpoint persistence. Android background process restoration is tested separately; closing or deleting a task is different. |
| Enable **Settings → Debug panel**, select an event, then open **Graph** and **Show decision details** | The same executable transition data produces the graph, guard/action decisions, microsteps, coverage and before/after state |
| Refresh, select the event, and open **Causal sequence**; use history arrows and **Live** | Separate Store identities, parent links, explicit missing predecessors, state history without running I/O again |
| Preview a prior eligible checkpoint and choose **Continue from here** | Restoring machine and navigation state together. An in-flight read may restart; the command does not undo external effects. |
| Open the offline QA demo; record a synthetic search and inspect or replay it | Explicit owner-approved developer Inspector, SDK-free CLI and MCP typed replay; one model, independent verification. A display-only export cannot replay or generate regression code. |

For a controlled failure/retry and cancellation, use [the simulator](#simulate-city-search-without-opening-the-app)
or [typed test scenarios](#verify) instead of relying on the timing of a public API.
For the source walkthrough see [How Weather uses Actron](docs/architecture.md);
the [capability map](../../doc/guides/capabilities.md) links to the rest of the library
without adding artificial complexity to this sample.

## Follow a synthetic search in the developer Inspector

Run `./gradlew :weather:debugTools:runOfflineWeatherInspector` to open the offline
demo. It does not open a network connection.

To exercise the protected transport on the **same computer**, explicitly run
`./gradlew :weather:debugTools:runProtectedOfflineWeatherInspector` instead.
Start the demo, request a protected viewer, and run the synthetic search.
Until you choose **Allow protected viewer**, the viewer shows Disconnected.
You can cancel, request a new connection, allow it and see the active search
without starting another request. **Complete fake response** advances the
same search. Detach or stop closes the local observation.

This separate demonstration uses a disposable, mutually authenticated TLS
connection bound only to IPv4 loopback, with synthetic phase frames and a
bounded queue. It is not a pairing flow for mobile devices or a LAN service;
it never sends queries, result data or commands. Neither demo is included
in the regular debug-tools JAR.

## Simulate city search without opening the app

Run `./gradlew :weather:debugTools:simulateCitySearch --console=plain` from the repository root.
Use `history` to see checkpoints, `back` to rewind one command (including virtual time), and
`reset` to return to the initial search. The session keeps the latest 128 rewind points in memory.
After rewinding, a new command continues from the restored point. The current path can be
saved to a new file with `save <file>`; it includes the search text and attempted results,
so share it only if the inputs are suitable. `replay <file>` starts at time zero and
replaces the session only after parsing and replaying the complete script. Files are
Weather-only, not Inspector recordings. No files are read or written unless requested.

Enter the following commands at the prompt:

```text
query London
tick 349
next
result 0
result 1
quit
```

At 349 ms the search is still debouncing. `next` advances the virtual clock to 350 ms.
The first result is rejected as stale; the second supplies an empty result list for the
current search. The simulator lists declared actions, reports eligibility for the supplied
payload, and shows the actual decision separately. It uses the real City Search definition
in an isolated branch; entry work is not run, no repository is called, and no app Store or
recording is opened. Use another `query` to replace the pending timer or `query` with no text
to clear it.

## Read the code

Start with search. It shows the whole loop without the forecast, platform hosts or debugger:

1. [CitySearchMachine](shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)
   uses `screenMachine` to declare search states, transitions and the `after` debounce timer.
   Its Loading entry calls the repository and dispatches a typed result.
2. [CitySearchComponent](shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchComponent.kt)
   uses `store.present` to connect screen intents and a read-only UI state to the machine.
3. [WeatherRootComponent](shared/src/commonMain/kotlin/actron/example/weather/app/root/WeatherRootComponent.kt)
   owns the Decompose stack. Features publish selection and Back through typed bridges;
   Actron doesn't own navigation.

[How Weather uses Actron](docs/architecture.md) explains the execution and lifecycle contracts.
Read [CityWeatherMachine](shared/src/commonMain/kotlin/actron/example/weather/feature/weather/presentation/CityWeatherMachine.kt)
for the weather screen's states, actions, events, and typed routes. Its `Refresh` action re-enters
the current state, and `onEnter` emits `RefreshChildren` to current weather, hourly forecast,
and weather advice. [WeatherMachines](shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)
installs the stores and connects those routes before startup.

## Concise machine setup

[WeatherComponentFactories](shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherComponentFactories.kt)
installs the search Store with `sessionMachine`. Outside a restorable root, it behaves like
`retainedMachine`: Decompose owns the Store lifetime.

## Session history and replay

Open **Settings → Debug panel** on Desktop, Web, iOS or Android debug. Select an event to
preview its screen without issuing a request. **Live** returns to the running app.
**Continue from here** restores an eligible checkpoint and can restart in-flight reads. It
does not undo remote effects. **Import** and **Export** next to the machine filter work with
view-only recordings; imported recordings cannot resume a session.

### Local Inspector handoff

**Export** saves a deliberately selected local display recording and **Import** opens
it read-only, without repeating HTTP calls or emitting live effects. The normal live
Weather Inspector shows the app's actual state; the local handoff is a separate operation.
Do not treat a view-only file as a restore point or typed replay input.

<details>
<summary>Recording sharing contract (reference, not part of the demo tour)</summary>

The Inspector's Export preview offers four explicit levels for the local
display file:

- **Strict redaction** (default): the existing restrictive projection for
  protected sharing, including removed result lists and identifiers; the imported viewer explicitly
  labels those results as omitted rather than claiming the original result was empty.
- **Hide city values (keep rows)**: retains the shape, order and duplicates
  of search results using synthetic placeholders.
- **Use city aliases**: stable per-file City A/B labels across search and
  forecast screens, independent request-generation ordinals, and opaque
  aliases for partial queries.
- **Retain city names**: intentionally reveals names and unambiguous matching
  full queries in the preview; partial and unmatched queries remain opaque. Other Weather payloads, real coordinates, details, errors and
  metadata remain restricted. Supported credential filtering is mandatory.

A strict imported recording offers Strict only: omitted rows cannot be recovered.
The selection is made over the same frozen recording. Confirm saves only
the exact preview, and a profile other than Strict is local-file only. Reopen
the confirmed file using Import and step through the screens/graph; it is
read-only and never reruns a search or emits live effects. Hidden/aliased
display values are not proof of anonymity. See the [typed privacy API](../../actron-timetravel/README.md#application-defined-privacy-for-shared-display-files).
The default strict projection intentionally sacrifices more display fidelity;
use the explicit alias/hidden levels when row count or a stale result matters.

</details>

The Android debug example can send one bounded, redacted recording through an explicitly
paired local connection. The developer-only Desktop receiver starts when you choose
**Receive one snapshot**. Its code expires after 90 seconds; opening an accepted
recording is read-only. The ordinary Android release APK and Desktop JAR do not include
this debug transport.

The Weather **Debug** app on iOS Simulator can [send the reviewed snapshot to the
same Desktop receiver](debugTools/developer-usb-inspector.md#ios-simulator) on the same
Mac. The hosted end-to-end test uses a synthetic recording and confirms that Desktop
opens the exact City Search **Retry** transition read-only. The unsigned Release
Simulator build excludes the sender. No physical iPhone, LAN, live streaming or remote
commands are supported by this workflow.

[OpenTelemetry decision metadata](../../actron-diagnostics-sdk/README.md#remote-inspector-boundary)
is separate from a recording. The adapter does not provide an iOS or Inspector transport.

### Debug and release initialization

The inspector lives in `debugTools`; Android release depends only on `shared`.
Both Android builds [restore the Weather session](docs/architecture.md#android-process-recreation)
when the system recreates a saved task. Release is minified with R8. City Search uses explicit
state IDs matching its previous inferred IDs. The named guards change its graph metadata, so
the definition version is now 19; this example does not migrate version 18 checkpoints.

### Automatically generated tests and recordings

Run `./gradlew :weather:debugTools:jvmTest --tests '*Generated*'` to write importable
recordings under `examples/weather/debugTools/build/generated-scenarios/`.
See the [test guide](debugTools/src/commonTest/README.md#record-and-replay) for details.

### Refresh causality smoke test

Run `./gradlew :weather:shared:jvmTest --tests '*WeatherRefreshTraceTest' --info`
for a text trace of one Refresh sent through the Weather component. The fixture
uses local stand-ins for the repositories and a fixed clock. Each arrow names
the source and destination Store instances and the destination input's outcome.
An unrelated Refresh at the same time is excluded; a missing parent is shown as
a gap. This is a test tool, not an Inspector UI or a new recording format.

## Verify

The desktop and offline examples are backed by actual Compose and Store scenarios.
Run the JVM test suite (search, forecast, advice, lifecycle, history, causal sequence,
recordings and generated regressions). The official MCP SDK verification tasks exercise
the protected read-only fixture and the application-owned typed replay host; see the
[MCP setup instructions](../../tooling/actron-mcp/README.md).
To inspect a closed example without an SDK, use these two commands:

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

The first command creates a deterministic fixture. The second reads committed Loading and
Success frames and explicitly reports any observation gaps. It does not need a local
server, MCP client, GUI, or account and does not execute live effects.

```sh
./gradlew :weather:shared:jvmTest :weather:debugTools:jvmTest
./gradlew :weather:shared:iosSimulatorArm64Test :weather:debugTools:iosSimulatorArm64Test
./gradlew :weather:webApp:jsBrowserDevelopmentWebpack :weather:webApp:wasmJsBrowserDevelopmentWebpack
```

On a disposable Android emulator only, run `bash scripts/verify-weather-r8.sh`.
It builds two release APKs with local debug signing, checks the R8 mapping for the exercised
action and state, then compares the same offline search failure before and after process
recreation. It clears Weather data on the emulator and temporarily disables its network.
This checks the exercised path and same-APK restoration, not compatibility between versions.

Weather data: [Open-Meteo (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/).
City data: [GeoNames](https://www.geonames.org/).

In a live debug session, select a Weather **Refresh** event in the history and open
**Causal sequence**. The columns are distinct machine instances. Arrows are based on
recorded parent links, not timestamps. Select a row to inspect that event, then use
**Back to sequence** to return. Missing predecessors are marked; imported recordings
do not contain causal links.

For a search edit, select its single event in the Inspector and open **Show
decision details**. The live search records the input step and each automatic
step (for example, **Idle → QueryChanged → Debouncing**). The app only publishes
the final stable state. An older recording without the text cannot recreate
those observations; expanding details never runs the machine again.

### Protected local Android owner demo (explicitly opt-in)

`-Pactron.weather.protectedOwnerDemo=on` adds the separate **Actron local Inspector demo**
launcher only to a developer debug APK. The ordinary debug and release APK checks must run
before this build. The demo uses a single synthetic City Search store and a read-only,
mutually authenticated loopback connection; opening the activity does not connect to a peer.
Each connection requires a separate local Allow or Cancel button, and backgrounding the
activity closes the entire session. The source of a display frame remains the committed
Actron decision and the existing redaction projection.

To exercise the demo from a disposable Android emulator, run
`bash scripts/verify-weather-owner-ui.sh` from the repository root. It builds the opt-in APK,
provisions an ephemeral identity and a loopback port in the app's private directory, and
runs the Android UI and Desktop-side wire controls together. The viewer cannot grant approval:
only the actual local buttons do so. The test reconnects to the same Loading request, observes
a redacted Success frame and checks that moving the owner Activity to the background actually
closes the connection. No real query, network data source, physical-device pairing, LAN listener,
or production transport is provided by this example.

The observation envelope itself is independent of TLS, Android, desktop and browser APIs.
The shared test fixture carries the existing v1 phase / v2 display packet, ordinal, drained
watermark and close marker as bounded bytes. A stream adapter reads only a fixed-size header
before validating the declared payload length; a message-oriented transport can decode the
same complete packet. The Weather display codec remains responsible for redaction. Tests
cover identical bytes and adjacent ordinals beyond JavaScript's safe integer range, rejected
length/version mismatches, and the actual redacted Weather payload. The same fixture also
shares admission/version and read-only demand bytes, bounded observation delivery, reconnect
and explicit gap handling across targets. The current TLS adapter retains transport
authentication and local consent. These are shared fixture contracts, not a browser
connection or a general public Inspector transport API.

The message-session fixture is a one-peer state machine over complete binary frames.
A separately authenticated transport can deliver one request at a time; each local consent
decision belongs only to its pending request and disconnect releases that attachment.
The session does not itself authenticate a peer or open a socket.

The protected browser **verification fixture** runs the actual synthetic City Search Store
and a separate Chromium viewer on an ephemeral authenticated loopback WSS session.
Use `./gradlew :weather:debugTools:verifyWeatherBrowserObservation` with the witness
Python dependencies, OpenSSL, certutil and Chromium installed (override
`-PactronBrowserWitnessChromium=/path/to/chromium` if needed). The viewer uses the
common Kotlin/JS codec. This does not enable a production HTTP server or remote commands.

The separate iOS Simulator reverse-observation witness keeps the simulator as
the logical provider while dialing the desktop viewer over outbound WSS.
Run `python3 examples/weather/debugTools/iosObservationWitness/run_ios_reverse_observation.py --repo .`
on macOS with the witness dependencies and Xcode installed. It creates and
removes its own simulator and installs only its own ephemeral CA there, not
in the host trust store. This is a simulator verification fixture, not a
production iOS remote Inspector or evidence of physical-device Local Network
privacy behavior.

### Local Safari compatibility witness (macOS, opt-in)

Enable Safari's **Allow Remote Automation** in its Developer settings yourself.
Build the real compatibility distribution and run either one of the isolated witnesses:

```sh
./gradlew :weather:webApp:composeCompatibilityBrowserDistribution --no-parallel --max-workers=2
python3 scripts/verify-weather-safari.py --dist examples/weather/webApp/build/dist/composeWebCompatibility/productionExecutable --output /tmp/weather-safari-fallback --variant fallback
python3 scripts/verify-weather-safari.py --dist examples/weather/webApp/build/dist/composeWebCompatibility/productionExecutable --output /tmp/weather-safari-auto --variant auto
```

The local HTTP server serves only the generated distribution. Its test-only index
response intercepts the synthetic `witness` geocoding query, first 503 then 200,
and never changes the distribution files. The fallback variant rejects precisely
one call to the generated capability probe and restores `WebAssembly.validate`
immediately; it does not disable WebAssembly generally. The real Safari automation
session clicks the Compose canvas Retry button, verifies the same query twice,
observes Witness City / Test Country, and checks that the actual intended JS or
Wasm bootstrap asset was successfully served. It writes a bounded receipt and
screenshot. Close the automation session at teardown. This is not a real API/CORS
or physical-device test. A passing interaction receipt requires separate visual
inspection of the screenshot before claiming raster parity.

Observed 2026-12-28 on Safari 27.2 (macOS ARM64, source `d76e8c17`): both
local interaction witnesses passed with the expected assets and two identical
queries. The fallback screenshot visibly rendered Witness City / Test Country;
the auto Wasm screenshot was blank despite the accessible result and actual
canvas click. Prior auto runs sometimes also produced zero-sized Retry geometry.
Do not treat this as verified stable Wasm rendering or as proof of the cause.
Mobile Safari is not covered by this witness. The normal distribution bootstrap
is unchanged.


### Temporary Skiko Safari 27.2 production Wasm workaround

The sample's normal `composeCompatibilityBrowserDistribution` now applies an
example-only Webpack transform to its production Kotlin/Wasm bundle, not the
Kotlin/JS fallback or debug builds. Safari 27.2 can mis-handle Skiko 0.150.2's
generated self-replacing Wasm import functions; see
[SKIKO-1230](https://youtrack.jetbrains.com/issue/SKIKO-1230) and the
[upstream workaround proposal](https://github.com/JetBrains/skiko/pull/1371).
On an unexpected generator shape, count, export fingerprint, or duplicate/mixed
module binding, the build fails and asks for review instead of rewriting unknown
code. The exact 996 export names are fingerprinted, not the minifier's variable
names. The transform runs after minification and before source map generation
with Webpack ReplaceSource. Delete this workaround when the upstream fix or
browser update is verified; do not make Actron core or other targets depend on it.

```sh
node --test examples/weather/webApp/verification/safari-skiko-glue.test.cjs
./gradlew :weather:webApp:composeCompatibilityBrowserDistribution --no-parallel --max-workers=2
```

Mac ARM64 verification, 2026-12-28: the original Wasm build had a white native
Safari window and WebDriver raster even after two animation frames. WebGL2 was
available, context not lost; a real failure emitted a size-range exception and
repeated `ParagraphLayoutCache` errors, while the Retry geometry was zero.
An isolated rewrite based on the upstream proposal rendered the result on the
same Safari. The normal Gradle build then patched exactly 996 forwarders; its
output Wasm bundle was byte-identical to that trial, and the JS bundle remained
byte-identical to the unmodified one. Both native Safari 27.2 witnesses again
passed Retry with two identical queries and visibly rendered Witness City / Test
Country in independently captured windows. Their WebDriver viewport PNGs matched
byte-for-byte (SHA-256 `02f232430c0ca122015c8a53f73c418d0aaac49269dbab5bf2870411bde3d047`).
The automatic mode served `originWasmWeather.js` plus both Wasm assets, not
`originJsWeather.js`; the recorded size/paragraph errors were absent.
Three Node tests passed; restoring the broken forwarder, removing export
fingerprinting, or enabling the transform for JS each failed a corresponding
assertion. This is selected source-mutation evidence, not PIT. No fresh
independent review was available. The same rebuilt distribution passed the existing
Playwright Retry scenario with actual headless Chromium on the Mac (desktop mouse
and Pixel 7 emulated touch viewport, Wasm assets observed). A disposable iPhone 18
Pro iOS 27.2 Simulator loaded the automatic Wasm bundle and both Wasm assets; its
native screenshot showed the Cities screen and search prompt behind Safari’s
first-run dialog. The mobile WebDriver session was rejected before interaction
(no matching host), so that initial trial did not confirm mobile Retry/keyboard
input. The disposable device was removed, leaving the owner’s existing simulator
unchanged. A subsequent [native mobile Safari Retry witness](iosApp/checks/mobile-safari.md)
confirmed both automatic Wasm and forced JS fallback on iOS 27.2 Simulator using
actual keyboard keys and touch. These are sample results, not support for arbitrary
Compose apps, all Safari versions or physical devices.
