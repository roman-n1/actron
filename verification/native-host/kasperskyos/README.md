# KasperskyOS ARM64 feasibility (not a supported target)

KasperskyOS is a separate OS/ABI, not the Kotlin/Native `linux_arm64` target.
This probe records a real incompatibility rather than silently accepting a
foreign ELF or adding a fake runtime shim. It makes no production Gradle,
publication, API, or security-policy change.

## Positive control: official SDK 2.0.0.179 QEMU ARM64

- Download the [official QEMU SDK](https://os.kaspersky.ru/download-community-edition/)
  for development use and follow its vendor documentation. The observed DEB
  was `KasperskyOS-Community-Edition-Qemu-arm64-2.0.0.179_ru.deb`
  (SHA-256 `21cfb42e24b827d52a0653ba46557a86351d4f5214a6f6705c5c4ee0bd6ff1ec`;
  the embedded file checksum manifest verified). Do not redistribute the SDK.
- Build the supplied `examples/hello` using its README's CMake toolchain;
  in the cloud verification the SDK was extracted into a disposable workspace
  and only its hard-coded SDK directory references were relocated. The
  original example source, package, security policy and kernel were unchanged.
- Build target `qemu`, then launch the vendor QEMU 9.2.4 using the generated
  command from target `sim` with isolated guest networking (`restrict=on`).
  The actual packaged Hello entity printed `Hello world!` on the serial
  console on December 24, 2026. Its ELF is AArch64 PIE with interpreter
  `/lib/ld.elf_so.2`; the security module was built and included normally.

This establishes SDK and QEMU readiness, not Actron execution.

## Link probe

Build the real Actron `linux_arm64` smoke archive with the version-matched
Kotlin/Native compiler, coroutines and atomicfu from the repository. The
`verification/native-host/compile.sh` builds the platform KLIB; with the same
`KONANC`, `COROUTINES_KLIB` and `ATOMICFU_KLIB`, the static export can be built
from the KLIB with:

```sh
export ACTRON_NATIVE_KIND=static # on revisions supporting this switch
bash verification/native-host/compile.sh linux_arm64
# On revisions where compile.sh produces a shared library, use the same KLIB:
"$KONANC" -target linux_arm64 -produce static \
  -library "$COROUTINES_KLIB" -library "$ATOMICFU_KLIB" \
  -library build/native-host/linux_arm64/actron-statechart.klib \
  -o build/native-host/linux_arm64/libactron_smoke \
  verification/native-host/NativeHostSmoke.kt
```

Set `KOSCEDIR` via the vendor SDK environment and pass the absolute static
archive path to the standalone feasibility command:

```sh
ACTRON_LINUX_ARM64_ARCHIVE="$PWD/build/native-host/linux_arm64/libactron_smoke.a" \
  bash verification/native-host/kasperskyos/link-probe.sh
```

It checks the KasperskyOS compiler target and real `actron_native_smoke`
export, links using only the vendor SDK toolchain/runtime, and exits nonzero
on incompatible linkage. It never substitutes a mock, a Linux library, or a
stub symbol. Successful linkage alone would not prove KPA packaging or guest
execution.

## Actual result

On source baseline `35fd3d09be9913052647f951e5b5740aaa3c70dd`, Kotlin 2.4.21,
coroutines 1.11.0, the real `linux_arm64` static archive was built successfully
(SHA-256 `16e2fe1bbf10761129a6f55304bbe298ff4fd1a0953839dc3c17cc0d1e23caee`).
The official `aarch64-unknown-kos` Clang 17.0.6 compiled the C host but the
vendor KOS link failed: 26 distinct unresolved symbols (full diagnostic,
with the linker error limit disabled), including Linux `syscall`,
`__errno_location`, `__fxstat`, and GNU C++ thread, clock, condition-variable
and exception ABI symbols. This is a real ABI/runtime mismatch; no Actron
binary or KPA was generated for KOS and no runtime support is claimed.

A native port needs a compatible Kotlin/Native compiler/runtime for
`aarch64-kos`, including the platform-specific runtime/GC threading,
monotonic clock, C/C++ ABI, coroutines and POSIX filesystem semantics. The
next acceptance gate is a real KOS-built runtime that can package and execute
Actron's state, event, cancellation and close smoke scenario on the vendor
QEMU guest without weakening its policy. Do not add a published KMP target
until that is demonstrated.

A separate [JavaScript feasibility path](js-probe/README.md) has a working
bounded interpreter control on the KOS guest. Its actual Actron JavaScript
artifact and guest run still need verification; it is not a native port.
