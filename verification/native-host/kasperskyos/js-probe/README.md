# Experimental KasperskyOS JavaScript path

This is independent of the incompatible Linux/ARM64 native archive. It is
not a supported Actron target or a runtime dependency of Actron. A local
experiment on official KasperskyOS CE SDK 2.0.0.179 QEMU ARM64 compiled and
packaged an embedded interpreter with the vendor toolchain and unmodified
Hello example security policy. The guest printed `KOS QuickJS Promise result:
42` and rejected a 32 MiB allocation under an 8 MiB memory limit. No remote
JavaScript, OS modules, filesystem/network bridge, or extra permissions are
used by the interpreter. That was a control only, not Actron.

## Reproduce the interpreter control

- Download MIT-licensed QuickJS 2026-06-04 from the
  [official source](https://bellard.org/quickjs/quickjs-2026-06-04.tar.xz).
  The tested tarball SHA-256 is
  `b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a`.
- Apply `quickjs-kos-allocator.patch` to a disposable copy. It implements
  allocation-size accounting with a properly aligned header and overflow
  checks because KOS lacks `malloc_usable_size`. It does not substitute zero
  accounting or remove the memory limit. This small, local interoperability
  patch has not been submitted to or reviewed by the upstream project.
- Compile `quickjs.c dtoa.c libregexp.c libunicode.c cutils.c` with the
  official `aarch64-kos-clang` using `-std=gnu11 -D_GNU_SOURCE -DACTRON_KOS_PROBE
  -DCONFIG_VERSION='"2026-06-04"' -fwrapv -fPIC -O2` and archive them using
  official `aarch64-kos-ar rcs libquickjs.a ...`. Do not include
  `quickjs-libc.c` (the runtime control needs no standard JS OS module).
- Copy the SDK's `examples/hello` to a scratch directory, replace its C
  example with `quickjs-kos-hello.c`, add the QuickJS headers as SYSTEM
  includes for that target, and link `libquickjs.a`, SDK `m` and `pthread`.
  Keep the original KPA packaging and security policy. Use the vendor CMake
  `qemu` target, then launch the generated `sim` command with only restricted
  user networking. Require both exact serial markers before declaring a
  control pass; an ordinary interpreter/GNU host run is not sufficient.

## Real Actron JS artifact

The isolated Gradle build uses the repository's actual `actron-statechart`
common and no-file-system source sets, not copied state machine logic or an
unrelated sample. Its branch-scoped CI job attempts a single self-contained
JavaScript executable, verifies both real `Machine.decide` runs in Node, and
uploads that exact JS plus digest. The Node validation is not KOS execution.
The next target gate is to embed that same digest-verified executable in the
working bounded KOS interpreter and verify the actual transitions, ignored
input and emitted event on the ARM64 guest. Asynchronous Store integration,
UI and production support are separate gates.
