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

On 2026-12-24 the exact artifact from [run 51543036327](https://github.com/roman-n1/actron/actions/runs/51543036327)
at commit `93457667d579c2515b0daf4d2ff4ed106b92e857` was verified and
embedded without modifying its bytes (SHA-256
`f9f05098768d76419726b134fa20119f30c570351a5395854e1b5750d438ac29`).
KPA installation and actual execution on the vendor ARM64 guest produced
both exact markers plus `KOS Actron JS passed, memory limit rejected oversized allocation`.
The host only accepts the two expected messages from the evaluated Kotlin/JS
artifact, and exits successfully only if the script completes and the 32 MiB
memory bound rejects a 64 MiB allocation. No KOS JS filesystem or network
bindings are exposed. The bounded 256 KiB stack and interrupt limit remain active.
This validates the pure decision function, not an asynchronous Store, UI,
native Kotlin/Native support or a supported distribution target.

### Reproduce the real guest test

Use the authorized SDK extracted/installed according to its instructions and
the previously compiled patched QuickJS archive. Download the CI artifact and
verify the Actions archive digest as well as the included SHA256SUMS. In a
fresh directory run:

```sh
bash run-kos-actron.sh /path/to/sdk /path/to/quickjs-2026-06-04   /path/to/verified/artifact /path/to/new/scratch
```

The script verifies the local artifact checksum, generates the C array from
the exact JS bytes, copies the SDK Hello example (without changing its security
policy), builds a KPA using vendor CMake and runs the vendor ARM64 QEMU guest
with restricted user networking. It requires the exact two emitted messages
and the post-evaluation memory check. The host needs the SDK's normal build
dependencies (including parted, fdisk and mke2fs). No SDK, generated KPA or
compiled JS is checked into this repository.

## Experimental asynchronous Store follow-up

The pure-decision baseline above remains a separate control. This follow-up
also compiles a real `MachineStore` using the pinned Kotlin/JS coroutines
runtime. It observes normal startup, a declared delayed transition and one
emitted Finished event. A separate machine closes before its deadline, waits
past that original deadline and proves there is no Done or Finished and the
entry coroutine has stopped.

The async host adds only bounded, single-threaded `setTimeout`,
`clearTimeout` and monotonic `performance.now` to QuickJS. Promise jobs are
drained before the next timer; callbacks are released on cancellation or
before invocation. The fixture checks the actual timer queue drains to zero
and retains the earlier memory/interrupt limit. It does not expose
filesystem, network or OS modules. Its queue and event loop are verification
infrastructure, not a production scheduler or Actron API.

The same branch-scoped workflow now checks all four Kotlin/JS markers before
uploading the exact bundle. For this later artifact use the optional async
mode, after verifying the CI artifact and its internal checksum as above:

```sh
bash run-kos-actron.sh /path/to/sdk /path/to/quickjs-2026-06-04 \
  /path/to/verified/artifact /path/to/new/scratch --async
```

The previous pure-only artifact and default host remain unchanged and can
still be tested separately. The async target pass was observed on December 24, 2026 on KOS CE
2.0.0.179 QEMU ARM64. [Run 51549037827](https://github.com/roman-n1/actron/actions/runs/51549037827)
at commit `6466739be37c818f2476f7fd8d37e4e115223291` produced an exact
Kotlin/JS bundle with SHA-256
`ec3dcae98026ff0eaee44da55a3d1cd8da2402398c0dc5e45cb7a4d712c92e6b`.
All four Node markers passed. The same bytes then ran in the actual KOS
ARM64 guest using the bounded host; all four markers, two canceled and six
fired timers, zero active timers, and rejection of the oversized allocation
were observed. This is asynchronous Store verification, not a native
Kotlin/Native target, UI or production support.
