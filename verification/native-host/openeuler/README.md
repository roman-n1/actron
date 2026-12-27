# openEuler native compatibility evidence

This is verification of the **existing** Kotlin/Native `linux_x64` target,
not a new Kotlin target, an independent compiler, an openEuler UI adapter
or a supported release coordinate.

On December 24, 2026 the official openEuler 24.03 LTS SP4 x86_64 VM image
was retrieved from the [xTom mirror](https://mirrors.xtom.de/openeuler/openEuler-24.03-LTS-SP4/virtual_machine_img/x86_64/)
and verified against the [official SHA-256 manifest](https://repo.openeuler.org/openEuler-24.03-LTS-SP4/virtual_machine_img/x86_64/openEuler-24.03-LTS-SP4-x86_64.qcow2.xz.sha256sum)
(`02bf2efa55b1c921ad3c8c5c563bd12cd601892d9906a1167b67254f884282b2`).
The actual QEMU guest reported `openEuler 24.03 (LTS-SP4)`,
`x86_64`, and kernel `6.6.0-159.4.3.154.oe2403sp4.x86_64`.
Only the disposable VM was used, with loopback SSH, restricted network,
and a separate low-privilege account and key for the smoke.

The existing [native host fixture](../README.md) was compiled from
`b36f4f02c8be7af29aa4a805e7c19747b933e99f` (current source plus
the observed-phase verification extension), using Kotlin/Native 2.4.21,
coroutines 1.11.0 and AtomicFU from its matching Maven POM. The exact
native executable and dynamic library were SHA-256 checked both before
and after transfer to the actual guest:

- native-host: `7a0d442fbe77b56ef146eb0a76c919be26e06cb2f8fed86a9a050d587c613c27`
- libactron_smoke.so: `84b1ba696aa57e7c129c69a88704c6d0573791b89c3c95481dc9bfee81115391`

The actual guest ran the normal fixture and the two observed invocations,
asserting Idle, Loading, Done, the Finished event, cancellation and close.
There was no simulated or substituted state-machine implementation.
The checked-in verifier was also run successfully against the same actual
guest and exact binaries after a fresh boot. This is native runtime
verification, not a GUI run.

## Reproduce

Use the official VM image and set up a disposable guest with a non-root
SSH account and a freshly generated local key through its normal
documented provisioning. Restrict its network and forward SSH only to
loopback. No passwords or image data are stored here. Verify the new
guest host key before the test (do not reuse an unrelated known host file).

Build the existing fixture using the matching `KONANC`,
`COROUTINES_KLIB`, and `ATOMICFU_KLIB` as in the
[native host instructions](../README.md), then run:

```sh
python3 verification/native-host/linux-distro/verify-guest.py --distribution openeuler-sp4 \
    --key /path/to/disposable-key --known-hosts /path/to/guest-known-hosts \
    --port 2222 --user actron --native-output build/native-host/linux_x64
```

The verifier checks guest identity and architecture, copies the exact
binaries to a newly allocated temporary directory, validates both
digests on the guest, requires the real C assertions to pass, and
removes only its own scratch directory. It does not configure the guest
or weaken authentication.
