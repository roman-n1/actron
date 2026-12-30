# Frozen JVM consumer

`scripts/verify-jvm-binary-upgrade.sh` compiles a minimal state-machine consumer once
against the published `1.0.0-beta.4` JVM artifact on Maven Central. Set
`ACTRON_CONSUMER_JAVA11_HOME` to a Java 11 installation before running it.

It runs the same SHA-256-checked consumer JAR on Java 11, first with the published
baseline and then with a JVM artifact published from the checkout into a fresh
local repository. Actron coordinates are exclusive to the corresponding
repository; the candidate consumer project contains no source to recompile.
Both executions verify which JAR actually supplied the runtime class.

This checks the exercised JVM statechart API and a dispatch/ignore path only.
It does not prove complete ABI compatibility, native compatibility, or historical
recording replay. Nothing is published to a remote repository.


A second independent frozen caller exercises the Decompose adapter with an actual
`DefaultComponentContext` and `InstanceKeeperDispatcher`. The published beta.4
runtime resolves Decompose 3.5.0 / Essenty 2.5.0; the staged candidate resolves
Decompose 3.7.0 / Essenty 2.7.1. On Java 11 the same application JAR must retain
exact Store identity, run initial actions and a command once, accept another
increment, and cancel the command and reject new inputs when the keeper is
destroyed. The candidate contains no source; every resolved Actron JAR is
compared against the staged bytes. We also check loaded class code sources and
log the complete production JVM runtime graph with SHA-256 digests, including
the actual Decompose and Essenty versions. The exercised behaviour is evidence
of this specific JVM migration, not an exhaustive ABI or Aurora runtime proof.

The script publishes only into a disposable local repository and reuses the
StateChart staging directory for the adapter check. The existing CI job allows
additional time for the second consumer and publications; assertions and the
original StateChart gate are unchanged.
