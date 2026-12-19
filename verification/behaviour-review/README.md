# Behavioural review verification

Run the same JVM fixture used in the review job:

```sh
./gradlew :behaviour-review:exportBehaviour
```

The generated `build/behaviour-review/scenario-calibration.txt` comes from
executing two synthetic definitions on the same typed inputs at the same
virtual times. The declarations and combined coverage are identical. In the
old definition a stale `Found` is accepted; in the candidate only a reply for
the current revision is accepted. The report shows the first differing step
and its actual guard outcome. Running the candidate with a different
activation ID seed must leave the projected observations equal.

This calibration is separate from the structural Git-baseline report. It
does not execute the previous Git revision, compare executor-side work, or
make redacted recordings executable.
