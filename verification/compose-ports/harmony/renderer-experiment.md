# OpenHarmony renderer comparison (experimental)

The normal ovCompose sample remains unchanged. This optional comparison isolates
one suspected renderer failure without modifying Actron, Kotlin Native, Skia,
the original Tencent checkout or the default HAR used by the build helper.

## Build the two HARs

The native compiler is the API 26 SDK used by the single-runtime example in
[README.md](README.md). Independently, the ArkTS HAR comparison uses the DevEco
OpenHarmony API 24 SDK (a root containing `24/ets`), its JBR 21 and bundled
`ohpm` / `hvigorw` on PATH. The Tencent source commit below is from the
ovCompose 1.6.1 branch; it is **not** asserted to be the exact source of
the KBA-007 bundled HAR.

```sh
git clone --filter=blob:none --sparse --branch ov/compose-1.6.1 \
  https://github.com/Tencent-TDS/ovCompose-multiplatform-core.git renderer
git -C renderer sparse-checkout set compose/ui/ui-arkui/src/ohosArm64Main/cpp
git -C renderer checkout --detach 59440e33ecd94e241d374320718a9244a887fed2
python3 -B "$fixture/build_renderer_hars.py" \
  --renderer renderer --output renderer-pair --arkts-sdk "$ARKTS_SDK_ROOT" \
  --reference-har vendor/harmonyApp/entry/libs/compose.har
```

Without `--reference-har`, the helper only prepares the two source trees.
It reads the pinned committed files, refuses existing output, and changes the
project SDK configuration identically in both copies. Only
`Compose.ets`'s XComponent type differs: `TEXTURE` versus `SURFACE`.
No third-party source or built binary is added to Actron.

With the reference HAR, the helper builds both variants and writes
`har-verification.json`. Both have the same 23 declaration files and
byte-identical declarations to each other; the declaration path set and
public `Index.d.ets` match the pinned sample. Some deeper declarations differ
from the sample (SDK imports/copyright), so this is not a full compatibility
proof. The two compiled ArkTS bytecode files must differ, and neither
replacement HAR may carry a native .so.

For an actual comparison, create two disposable copies of the **same**
fresh single-runtime `harmonyApp` from the main guide. Replace only
`entry/libs/compose.har` in each with the corresponding
`renderer-pair/{texture,surface}/compose/build/default/outputs/default/compose.har`.
Use distinct test bundle IDs and the same OpenHarmony SDK, native files and
strict signing policy. Build and verify each HAP separately. In the actual
guest, tap Run Actron twice and capture three screenshots, three accessibility
trees and the scoped application log. Require visual text to read
`Runs: 0`, `Runs: 1`, `Runs: 2` and the machine's two actual ordered
Idle → Loading → Done → Finished sequences. A changed accessibility tree
or screenshot hash alone is not sufficient.

## Observed comparison, December 25, 2026

OpenHarmony 7.0.0.39 API 26 ARM64, isolated Oniro QEMU guest with four
virtual CPUs; unverified-HAP policy denied. Both HAPs were signed and
verified. Both included the exact same single-runtime Actron/Compose
`libkn.so` (SHA-256
`00f2d4acc305fde1e1bab1fea0624f80d202f98ac38df41fd4dda277d98456d1`),
Skia, Skiko bridge and C++ runtime. The package-specific `libentry.so`
was rebuilt from the same source. The helper subsequently rebuilt both HARs;
their compiled `package/ets/modules.abc` bytes matched the tested variants.

| Mode | Actual machine and accessibility | Actual raster | Scoped EGL errors |
| --- | --- | --- | --- |
| TEXTURE | Two successful runs, 0 → 1 → 2 | Stale at 0 after both taps | 37 `eglMakeCurrent error` |
| SURFACE | Two successful runs, 0 → 1 → 2 | Visually inspected 0 → 1 → 2 | None in the captured app log |

Signed HAP SHA-256:
- TEXTURE: `173391627ac4e343ac5e03dd21affb31f574ca92fbdd04d3151a6d08e1697f62`
- SURFACE: `b03295140908f885231f704671f91eb9a130a2e67594fd6b0a5c10ab2c5b8511`

SURFACE screenshots SHA-256 (initial, first, second):
- `79255a067036a9d7891f22537b61564cfd50b1c61e117990bc6e50b829ff8c55`
- `c650c260f02d91ab8c3b7836945c63e94c1196067cf3af2c397b8332d44229a5`
- `184a28122feb18479348d6a9d505f89f3077de18b8272d56f249ec94ea989f9a`

The button text and taps worked, but its background was not visible in
the SURFACE run. Complex Compose layouts, clipping, transparency, native ArkUI
interop/layering, accessibility outside this smoke, and physical-device
rendering remain separate test requirements. Do not select SURFACE globally
or advertise full Compose parity from this result. This is a real
OpenHarmony test, **not** a Huawei HarmonyOS NEXT device test.
