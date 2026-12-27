# Aurora Compose control (experiment)

This is the vendor-renderer control for a separate, real Actron host experiment.
The screen shows `Runs: 0`; press **Run** twice on an Aurora guest and verify
`Runs: 1` then `Runs: 2`. This checks rendering, input and recomposition, not
Actron or Jetpack Lifecycle. The final Actron check must observe actual machine
phases, not reproduce this counter's behavior.

On Docker-enabled Linux x86-64 with Java 17 and Git LFS, start the isolated build:

```sh
bash verification/compose-ports/aurora/build-aurora-compose-control.sh x86_64 "$PWD/build/aurora-compose-control"
```

The [Aurora Multiplatform](https://omprussia.gitlab.io/kmp/docs/book/main.html)
port is alpha. The helper pins the public StudentBox template, vendor Maven
commit, SDK image and official Gradle distribution. It does not change the root
Gradle build. An RPM is a packaging result, not a device launch.
