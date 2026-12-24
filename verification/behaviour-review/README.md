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

`version-comparison.txt` separately exercises versions 1 and 2, which have
different typed action and context schemas. Their adapters take the same
synthetic input and virtual time and explicitly project domain revision, the
command registrations, pending timer deadlines, and observed guard outcomes.
The fixture tests a value-specific approved difference and rejects a missing
observation on either side as incomplete. A fresh reply is a negative
control. This is a fixed fixture, not a generic diff of application releases.

`search-observations.tsv` exports the candidate's actual fixture decisions using
a versioned, fixed synthetic schema, separate from application recordings.
A future cross-revision comparison must run both trees and retain each build's
Git provenance separately. An absent emitter is not equivalent to the candidate.

To emit actual candidate observations without the calibration's hard-coded
guard expectations, use `./gradlew :behaviour-review:exportSearchObservations`.
It writes `build/search-observation-export/search-observations.tsv` within this
module. The PR workflow compares these bytes against the checked report when
both are built from the same tree. This endpoint remains fixture-only and does
not fetch a baseline or infer equality against another commit.

Run `bash scripts/verify-search-guard-drift.sh` from the repository to prove the
cross-build comparison detects a guard-only change. The script creates two
detached worktrees from the current commit, makes a one-line synthetic change to
the test fixture in one, builds both and compares their actual observations.
Only the stale reply at 350 ms should differ; the real guard isn't edited and no
branch is pushed. This is separate from the normal comparison of the two PR
revisions.
