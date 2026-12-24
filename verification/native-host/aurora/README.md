# Actron Aurora OS smoke host

This sample exercises the existing C export `int32_t actron_native_smoke(void)`
from a native Qt/Silica application. It runs one check at a time off the UI
thread. Zero means success; a nonzero result is shown unmodified. It is not a
Compose port and needs no app permissions.

## Package and validate on Aurora OS

1. Use Aurora SDK 5.2.1 / build 5.2.1.200, and select the target that matches the
   actual guest (check the emulator/device architecture). Stage Actron's
   architecture-matched Kotlin/Native archive as `native/libactron_smoke.a`
   in this sample. Build the archive using `ACTRON_NATIVE_KIND=static` with
   the sibling `compile.sh`. The Qt application links against this archive
   with the Aurora toolchain; it does not install a separate shared library. Do not copy a
   Harmony/OpenHarmony or JVM artifact.
2. Open `io.github.romann1.ActronSmoke.pro` in Aurora IDE and build the RPM,
   or use `sfdk` with that SDK target. Use the SDK's documented signing
   and RPM validation for your development device/emulator.
3. Deploy the validated RPM with `adt device deploy <package.rpm>` and run
   `adt device app start io.github.romann1.ActronSmoke` in the normal
   sandbox. Press **Run state-machine check** and verify **Actron check
   passed**, then run it again. Keep emulator and device evidence separate.

Docs: [SDK targets and sfdk](https://developer.auroraos.ru/doc/sdk/app_development/build/build_engine/sfdk),
[ADT](https://developer.auroraos.ru/doc/5.2.1/sdk/tools/adt),
[Libauroraapp](https://developer.auroraos.ru/doc/software_development/reference/interface_and_interaction/libauroraapp).

## Host-only controller regression test

On a host with Qt 5 development tools, shadow-build and execute `tests/desktop.pro`
(e.g. `qmake ../tests/desktop.pro && make && ./smoke-controller-test` from
`build/`). It deliberately links a synthetic C function, not Actron.
It verifies a background call, duplicate click rejection, propagation of a
controlled failure code, and a subsequent successful run on the GUI thread.
These checks do not substitute for an Aurora RPM/emulator test.

To exercise the real Linux Kotlin/Native library through this controller, use
`qmake ../tests/real-library.pro ACTRON_NATIVE_LIB=/absolute/path/libactron_smoke.so`
from a different shadow-build directory, then run `make` and
`./smoke-controller-real-library-test`. This verifies the actual native
state transitions on Linux, not an installed Aurora package.

## Actual guest core verification (not a Qt UI test)

On a disposable Aurora 5.2.1.200 x86-64 development emulator, compile the
existing `host.c` against the x64 Kotlin/Native **static** archive using the
matching Aurora SDK target (link `-lstdc++ -ldl -lpthread -lm`). With the
emulator booted and its generated SSH host key verified, run:

```sh
python3 verify-core-on-guest.py --disposable-guest --port 2223 \
  --key /path/to/generated/development/key --known-hosts /path/to/verified/known_hosts \
  --native-host /path/to/aurora-native-host
```

The verifier only connects to loopback, checks guest OS/version/architecture
first, transfers the exact binary to a new guest-owned temporary directory,
checks SHA-256, runs twice and requires actual state, event, cancellation and
close markers. It removes only that temporary directory. It does not install
an application, bypass package validation, or prove that Qt/Silica displays.

On the official standalone emulator 5.2.1.200, ADT reported acceleration `off`
but generated `-cpu host --enable-kvm`. A separate local software (TCG)
launch of the vendor QEMU 9.1.1 with loopback-only ports and restricted guest
network booted the x86-64 OS. The two native-host runs passed on that guest.
The existing signed RPM and native Qt UI have a separate acceptance gate.
