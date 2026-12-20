# Historical timer recording

`beta4-pending-timer.recording` in the timetravel JVM test resources is the
second segment written by the **published 1.0.0-beta.4**
`RecordingFileSink`. The start schedules a 350 ms timer. Rotation retains
only the second segment, so its opening checkpoint is the only source of
the pending timer. It contains the original timer firing, not a synthetic
replacement appended by the reader. No application or user data is used.

The current reader must report that segment 0 is absent, recover the timer
and its deadline from segment 1, and strictly replay the firing to
`Completed`, consuming the same timer ID. This is one executable JVM
recording, not a compatibility guarantee for other formats or platforms.

## Reproduce the fixture

Run from the repository root. Set `BETA4_CP` to a colon-separated classpath
containing the published Maven Central JVM artifacts below and their runtime
dependencies (Kotlin stdlib 2.4.21, coroutines 1.11.0, serialization core and
JSON 1.11.0). Do not use any current Actron class or JAR. Use a Kotlin
2.4.21 compiler and its serialization plugin (`SERIALIZATION_PLUGIN`).

```sh
out=$(mktemp -d)
kotlinc -jvm-target 11 -Xplugin="$SERIALIZATION_PLUGIN" -classpath "$BETA4_CP" \
  actron-timetravel/src/jvmTest/kotlin/actron/timetravel/file/LegacyTimerModel.kt \
  verification/historical-recording/WriteBeta4Timer.kt -d "$out/writer.jar"
java -cp "$BETA4_CP:$out/writer.jar" actron.timetravel.file.WriteBeta4TimerKt \
  "$out/beta4-pending-timer.recording"
cmp "$out/beta4-pending-timer.recording" \
  actron-timetravel/src/jvmTest/resources/actron/timetravel/legacy/beta4-pending-timer.recording
```

SHA-256 of the baseline inputs and resulting fixture:

```text
93cc79cc16ae55689459720a3ca09aaf82babdcd9234abbd3d2374509785b619  actron-statechart-jvm-1.0.0-beta.4.jar
358ea1192a409f40f6199459f09e501941f14a9c18eb13942473122cbad8b646  actron-persistence-jvm-1.0.0-beta.4.jar
1b139814d65eb2f0a4be5374580b7f79e0360f861208dc1bb3fc861f2fa9c8b1  actron-timetravel-jvm-1.0.0-beta.4.jar
41978c5eaa45b7d6e793d0aaa29c1c341035c51ed94417331230a970de5c3636  beta4-pending-timer.recording
```
