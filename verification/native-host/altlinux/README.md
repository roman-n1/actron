# ALT p11 native compatibility evidence

The existing Kotlin/Native `linux_x64` target also executes on the Russian
ALT p11 Starterkit 11 (Salvia), without a separate compiler or new
Actron target. No desktop or graphical rendering claim.

On December 24, 2026 the official [ALT p11 community cloud image](https://download.basealt.ru/pub/distributions/ALTLinux/images/p11/cloud/x86_64/)
`alt-p11-cloud-x86_64.qcow2` was verified against its official SHA256SUMS:
`af76a6727849c1f4856d5b51a4a74e90e695724f4be505749a153fbebf61f370`.
The actual QEMU guest reported ALT Starterkit 11 (Salvia),
`ALT_BRANCH_ID=p11`, x86_64 and kernel `6.12.110-6.12-alt1`.
Cloud-init authorized a fresh non-root test account with an ephemeral
key, and the guest network and forwarded SSH were isolated.

The **same exact binary** already checked on
[openEuler](../openeuler/README.md) was re-used, not rebuilt against
a different libc or substituted with a mock:

- native-host: `7a0d442fbe77b56ef146eb0a76c919be26e06cb2f8fed86a9a050d587c613c27`
- libactron_smoke.so: `84b1ba696aa57e7c129c69a88704c6d0573791b89c3c95481dc9bfee81115391`

Both file hashes were checked in the actual guest. The standard
C smoke and both observed runs verified Idle → Loading → Done,
Finished event, cancellation and close. The shared Linux guest verifier was run successfully again after a
fresh boot: it checked the exact branch and both digests, ran the same
real C fixture, and removed only its own scratch directory.

## Reproduce

Use the community cloud image and a normal cloud-init NoCloud seed with
a separate non-root user and key, restricted network and loopback SSH
forwarding. After checking the disposable guest's host key, build the
existing Linux native fixture as described in
[Native host verification](../README.md), then run:

```sh
python3 verification/native-host/linux-distro/verify-guest.py --distribution alt-p11 \
    --key /path/to/disposable-key --known-hosts /path/to/guest-known-hosts \
    --port 2222 --user actron --native-output build/native-host/linux_x64
```

This checks standard Linux binary compatibility on a real ALT guest,
not desktop/Compose compatibility or a distinct distribution release.
