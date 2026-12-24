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
and builds only the native KPA (vendor template ID QrWriter). It does not
build a boot image, flash hardware, or install software. The vendor
example's permissive development security policy is **not appropriate for
production**; a device deployment needs a reviewed, least-privilege
solution policy and real target testing. The UI adapter itself exposes no
JS filesystem/network/OS modules.

The target gate is currently pending: compile the actual UI JS, validate
the C bridge, build the native KPA, and ultimately verify visible button
events on a real Raspberry Pi 4B. A valid package alone is not proof of
working UI or an officially supported Actron distribution target.
