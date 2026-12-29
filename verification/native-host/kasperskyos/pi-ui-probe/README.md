# Experimental Raspberry Pi 4B native UI adapter (not a supported target)

The KasperskyOS CE 2.0.0.179 QEMU package does not contain the framebuffer
client, SDL2/Nuklear/Skia renderer and the graphical example that the separate
Raspberry Pi 4B SDK includes. The unmodified vendor
`framebuffer_qr_writer` example's `QrWriter.kpa` target was compiled on
December 24, 2026 using the actual Pi SDK, not a Linux substitute.
This is package-build evidence only: no physical board or GUI run.

The original pure `Machine.decide` fixture remains as a separate regression
control. The native C adapter now opens a real `MachineStore` session with a
bounded, per-runtime monotonic timer queue. Each native screen owns one
runtime: the view only reads phase and submits typed Begin, Finish or Reset.
The same-thread pump drains due work without sleeping for future deadlines.
The Store, not the renderer, owns the delayed transition and its completion
notification. The explicit `shutdown` call waits for Store closure, verifies
no owned timer/job remains, and rejects subsequent input. The debug counters
are test observations, not an atomic production presentation snapshot.

This is a verification-only C interface, not a released ABI. Neither Qt/QML
nor Compose Multiplatform is required. A future QML/Qt or SDL/Nuklear view can
use the same action/state contract; the native wrappers and distribution
packages remain target-specific. The QEMU SDK has no Qt/QML renderer; Qt use
in Kaspersky Thin Client does not establish a public CE Qt SDK.

## Compile and verify without a screen

The same-repository workflow `kasperskyos-pi-ui-probe.yml` builds repository
Kotlin sources and checks both the original decision fixture and the real
Store in Node. It uses pinned MIT QuickJS source to run the same exact JS
through the C bridge on Linux; the artifact contains the single JS and its
SHA256SUMS. This is a host control, not KasperskyOS runtime evidence.

The `run-kos-ui-contract.sh` runner embeds the digest-verified artifact and
builds the same C bridge and contract against the official CE QEMU SDK. It
uses the vendor Hello emulator example only as a headless test package, with
unchanged sample security policy. A real guest run must emit all three
contract markers (elapsed timer and one event; reset cancels timer; close
drains work and isolates sessions). No screen, board, or GUI provisioning
is required. Compile QuickJS with the exact QEMU SDK compiler as described
in [js-probe](../js-probe/README.md).

```sh
bash run-kos-ui-contract.sh /path/to/qemu-sdk /path/to/quickjs-2026-06-04 \
  /path/to/verified/artifact /path/to/new/scratch
```

## Headless asynchronous Store receipt (2026-12-29)

The repository's Kotlin/JS executable from main `301036165bf9495da6950d0d7a12795405403b3a`
plus this fixture change produced a verified single JS artifact with SHA-256
`4bd6e751915905b56a5621bc98a7b5e7afaea8b5a1eec0e8f15aec8c903533f3`.
The original pure decision contract, actual asynchronous Node contract, and
strict Linux C contract against the same bytes passed. A first 350 ms fixture
was too short to reliably observe intermediate Loading in software emulation;
its diagnostic rerun exited 0 but stdout did not provide the required markers.
The final fixture retains a real, measured 2,000 ms deadline and cancellation
checks beyond that deadline; it emits explicit stderr markers and requires
normal process exit 0. No timer is simulated or skipped.

The same final artifact was compiled into a KPA using the verified official
KasperskyOS CE 2.0.0.179 QEMU ARM64 SDK and the ported QuickJS allocator.
The actual guest installed and ran the test package. The serial log contained
all three expected markers exactly once and the execution manager reported
normal exit code 0. Serial SHA-256:
`98d678fa70bd4adab98de77d51a9afda95cccc667df787bc3c8ad21838b6dbc8`.
This proves the C/Store bridge, real timer, one event, reset and close cleanup,
and independent sessions on the target guest. It does not prove graphics,
physical board operation, Qt or Compose support, or a native Kotlin/Native ABI.

## Build KPA using actual Pi SDK

Use the [official SDK download](https://os.kaspersky.ru/download-community-edition/)
for Raspberry Pi 4B, 2.0.0.179, and the same MIT QuickJS source/version and
allocator portability patch documented in [js-probe](../js-probe/README.md).
Compile QuickJS with the Pi SDK compiler (not the QEMU or Linux ABI).
Keep the vendor renderer/input headers local to that SDK; no vendor source
or packages are distributed in this repository.

```sh
bash build-pi-kpa.sh /path/to/pi-sdk /path/to/quickjs-2026-06-04 \
  /path/to/verified/artifact /path/to/new/scratch
```

The script generates a header from digest-checked exact bytes, stages the
original Actron demo in a disposable copy of the vendor QR example,
and builds only the native ActronPiUi KPA. It renames the app EIID to
actron_pi_ui.ActronPiUi, excludes the QR-only dependency, and omits the
vendor boot-image CMake directory entirely. It does not build a boot image,
flash hardware, or install software. The vendor
example's permissive development security policy is **not appropriate for
production**; a device deployment needs a reviewed, least-privilege
solution policy and real target testing. The UI adapter itself exposes no
JS filesystem/network/OS modules.

## Historical synchronous UI package evidence

On December 24, 2026 [run 51552359106](https://github.com/roman-n1/actron/actions/runs/51552359106)
at source commit `3d056677661fd18b16b2d2e5687da98bcda75b80` compiled and
passed the Node UI-machine contract. The exact JS SHA-256 was
`194030086a01d58a4c98f53f50eaa23772d3227e603351a92358f957cecf179a`.
The actual C bridge exercised transitions, reset, invalid input and
independent sessions against those bytes in Linux QuickJS. With the
same verified artifact, the vendor Pi 2.0.0.179 SDK compiled the original
native C/C++ UI, linked the real Pi QuickJS archive and packed/verified
`ActronPiUi.kpa` (SHA-256
`93fdecf0779624c6eab5c2068daf81817c75913a3c6e437e2808bfda3d363755`).
The extracted AArch64 package binary matched its manifest digest and
contained the exact JS once, app EIID matched, and QR-only dependencies
were absent. No SD-image target was generated. The unsigned KPA and
vendor libs remain local; they are not redistributed here.

A physical Raspberry Pi GUI run, real input/presentation, and reviewed
device provisioning policy remain unverified. A valid package alone
is not proof of working UI or an officially supported Actron distribution
target.
