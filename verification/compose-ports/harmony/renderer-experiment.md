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

The original fixture used clickable Text, not a styled Material Button,
so a persistent button background was never expected.

### Extended Compose UI smoke

With the same KBA core and the freshly rebuilt SURFACE HAR, an extended
`ActronScreen.kt` also rendered a Material Card with rounded corners and
elevation, a blue Material Button, a Canvas progress bar clipped to rounded
bounds, and a Checkbox. On the same OpenHarmony ARM64 image, real button
taps produced Runs 0 → 1 → 2 and visible empty/half/full green progress,
then a real checkbox tap displayed the three observed phases. All four
screenshots were inspected; the scoped native log shows exactly two ordered
machine cycles and no EGL errors. The test did not simulate the responses.

- Fresh single-runtime libkn.so SHA-256: `1c2d2526f1e0c20c5c84ce3ce6180168f93442897f2db5b82ead49eb8666f6ea`
- Verified signed HAP SHA-256: `a0b9245d38a1cefc6a7bced28706e0d63e697fb25f808e1e306d43fa096cf0a9`
- Initial, first, second, checkbox screenshots respectively:
  `60d63325de197731cc5dbfb242947cc9f00ea9265ef67aa85ce5f6de66b7f3c1`,
  `79957dbf91562551e1662664ca52e12acc9a3601af39b836ccaac344ba7a08ce`,
  `2eb74d7d9f01804afacd4c175a89445abfb11119b458b4290013f8a1d83c096b`,
  `b54ec3a2f5628e2a4264a72a1179ab8040f98bef882fd49f3d7f984b04856ba4`.
- Scoped application log SHA-256: `d563754af6252134a6501505289e9fcf7d98fe7e138d7e0bf6c5cb3ccd26d620`.

### Native ArkUI interop smoke

The extended fixture also embeds three actual ArkUI Text views through
Tencent's pinned sample ArkUIView wrapper and pre-registered `text` builder.
They use BACK, FORE and TOUCHABLE containers, distinct colors, and actual
native click callbacks. These are native views, not Compose placeholders.
On the same isolated OpenHarmony 7.0.0.39 ARM64 image, strict signed HAP
policy, all three views were visible in the raster and tree; tapping each
logged its corresponding native `Text Clicked` callback. Then two real
Compose Material Button taps gave actual Runs 1 and 2, empty-to-full clipped
Canvas progress and two ordered Actron cycles in the same process, with all
three native views still visible and no eglMakeCurrent errors.

- Fresh single-runtime libkn.so SHA-256: `5d2e9e83897fd5355ae2095ee22caa8db307096863417fcffc414fc131bdcaca`
- Verified signed HAP SHA-256: `b4224e9ed23184cccd17fb15e0e3e0cf260b6f01619200c220228dc8da1ab72f`
- Screenshots 0, 1, 2: `455987968edaac355a1f00127fba89579d89cdf42352601fe3e208492b73ca61`,
  `c32f2d8bd1b41ec24c547ff2af4cfdeaba6e3c5b0076c481ddd630b8783453dc`,
  `d3bd2ee06ac4f256838f816e78270f8e56addcb8eca4b2cfc50ee4e1bd15b85f`.
- Scoped application log SHA-256: `9d6a831ea4ea9e6f16bf2991bd62ede225f5a59e0a1d3b46a72e77090fced743`.

### Fresh exact-source recheck

The final formatted fixture was built again by the normal Actron KLIB helper
from the pinned sample, not the earlier candidate directory. The explicit test
labels the detail counter as *Observed phases*. Local lint and all 21 host
tests passed. The installed signed HAP produced the same two real machine
cycles in one process. Its three native ArkUI views each received a real click
before and after the Checkbox expanded the layout and moved their bounds
down by 14 pixels. All four raster captures were visually inspected;
the scoped log has two native clicks for each container, two machine
cycles and no eglMakeCurrent errors.

- Fresh libkn.so SHA-256: `e241e30f5a38b78cd377017e393d09b3e3ce3a4d98014028a4c320a51ae1e2a8`
- Verified signed HAP SHA-256: `643ce4fdb88f53960f4bb0be121ee063c484c6404c6f0f31c0e0059138c7eb06`
- Raster SHA-256 values (initial, first run, second run, expanded detail):
  `57b81dae41c215421dcb1b672b9001d2f59b2676589bdcf55dd3365341ece5ad`,
  `ae9e9e9a19cb341c98d7660e446f70baaf2b15e5159fd508d606cb038ca765bc`,
  `24864c49d7d03a7f9ca6dd981deb348a3c1b5751f5631e1932145aa7b94f41a1`,
  `75fc0306f4ce3758599fe3947882a4c187229860eb47a580ccda5911cbc02cb0`.
- Scoped application log SHA-256: `952545bfed510ab6482d0127421c3b56f5805d1d1318710eba31c2b40ec37572`

![Actual OpenHarmony screenshot after both Actron runs, expanded detail and native ArkUI views](renderer-proof.png)

The verified screen has three simple non-overlapping native views. Complex
overlapping layers, video, transparency, keyboard/text input, accessibility
outside these smokes and physical-device rendering remain separate
requirements. Do not select SURFACE globally or advertise full Compose
parity from this result. This is a real OpenHarmony test, **not** a Huawei
HarmonyOS NEXT device test.
