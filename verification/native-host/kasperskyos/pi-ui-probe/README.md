# Experimental Raspberry Pi 4B native UI adapter (not a supported target)

The KasperskyOS CE 2.0.0.179 QEMU package does not contain the framebuffer
client, SDL2/Nuklear/Skia renderer and the graphical example that the separate
Raspberry Pi 4B SDK includes. The unmodified vendor
`framebuffer_qr_writer` example's `QrWriter.kpa` target was compiled on
December 24, 2026 using the actual Pi SDK, not a Linux substitute.
This is package-build evidence only: no physical board or GUI run.

This original demonstration makes the actual Actron `Machine.decide` own
the three states and typed transitions. It exposes a fixture-specific JS
session factory (one machine per screen), and a bounded QuickJS C adapter
with explicit failure and close. Native SDL2/Nuklear/Skia renders the
phase returned by the machine and sends Begin, Finish, or Reset; there is
no duplicated mutable phase in the view. Invalid Finish, duplicate Begin,
and cancellation/reset are checked at the actual machine boundary.
The earlier asynchronous Store guest test remains independent; this
first UI is intentionally a synchronous decision adapter, not an async
UI scheduler or public Actron API.

## Compile actual UI machine

The branch-scoped workflow `kasperskyos-pi-ui-probe.yml` builds repository
Kotlin sources and checks the exported API in a Node context. It uploads
the single exact JS and SHA256SUMS. Verify the archive digest and internal
SHA256SUMS before embedding. The `bridge-contract.c` test runs the real
same artifact via the bounded QuickJS adapter (no display necessary).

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

## Actual build evidence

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
