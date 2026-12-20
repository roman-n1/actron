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
