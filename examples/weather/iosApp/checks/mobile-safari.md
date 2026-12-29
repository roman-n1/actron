# Native mobile Safari Retry witness (opt-in)

This is the Weather **web** compatibility distribution opened in real iOS Safari,
not a mobile viewport emulation, native Weather app test, or a physical iPhone test.
Use macOS ARM64 with Xcode, an installed iPhone device type and iOS Simulator runtime.
The disposable device must provide the Russian on-screen keyboard; the witness
actually taps `т`, `е`, `с`, `т`. No SafariDriver or system browser permission is needed.

From the repository root:

```sh
./gradlew :weather:webApp:composeCompatibilityBrowserDistribution --no-parallel --max-workers=2
python3 scripts/verify-weather-mobile-safari.py \
  --dist examples/weather/webApp/build/dist/composeWebCompatibility/productionExecutable \
  --output /tmp/weather-mobile-safari-evidence \
  --device-type com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro \
  --runtime com.apple.CoreSimulator.SimRuntime.iOS-27-2 \
  --variant both
```

Use a new output directory. The script creates and deletes its own device;
it never takes an existing UDID. It serves only the selected distribution on
loopback and intercepts all synthetic city-search requests including partial
keyboard input. No real Open-Meteo search is required. The first complete query
returns 503; Retry must send the identical complete query, which returns the
synthetic result. The test captures real touch pointer events and checks which
actual bootstrap assets were served. Forced fallback changes one exact generated
capability probe, not the browser's WebAssembly settings. The input field may
have a hidden DOM editable element; the test uses real keyboard keys instead
of assuming the accessible canvas TextView itself owns keyboard focus.

The native UI test is opt-in. The harness selects it explicitly and rejects
skipped tests. A readiness signal from XCTest opens the exact local page only
after Safari first-run setup, instead of racing the system notice. Each mode saves its test result bundle, screenshot, bounded
receipt and actual JS/Wasm bootstrap hashes. Inspect the error/result screenshots
before claiming rendered parity. Earlier partial prefixes are allowed, but
there must be exactly two identical complete queries and real touch events.

Observed 2026-12-28 on an iPhone 18 Pro iOS 27.2 Simulator, Xcode 27.3, Apple
Silicon Mac: both the automatic Wasm and forced JS fallback paths passed one
XCTest each; the complete portable command above repeated both on another newly
created device, and cleanup left the pre-existing owner simulator running. In both, `т → те → тес → тест → тест` was observed and both touch
inputs were captured (search field and Retry). Native screenshots visibly
showed `тест`, `Witness City`, `Test Country`. Auto requested `originWasmWeather.js`
and two Wasm assets, not `originJsWeather.js`; fallback requested the JS
bootstrap, not the Wasm bootstrap. The Wasm production bootstrap SHA-256 was
`d98ab64d1d1edba311fb42da7fa1b5568d73bcf35052cfcd2575d33e0d6da1a1`, from
[#309](https://github.com/roman-n1/actron/pull/309)'s verified production transform.
This proves the local example on that iOS runtime, not every mobile browser,
physical device, network/CORS path or published Maven artifact.

The standard-library harness checks can be run on a host without iOS:

```sh
python3 -m unittest discover -s scripts -p 'test_weather*safari.py'
```
