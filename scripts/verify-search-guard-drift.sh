#!/usr/bin/env bash
# Positive control only: independently build the unchanged search fixture and a
# synthetic branch with a deliberately more permissive *fixture-only* guard.
set -euo pipefail

# Worktrees and the synthetic commit are local; no refs are created or pushed.

root=$(git rev-parse --show-toplevel)
base=$(git -C "$root" rev-parse HEAD)
base_tree=$(git -C "$root" rev-parse "$base^{tree}")
scratch=$(mktemp -d)
before="$scratch/before"
after="$scratch/after"
cleanup() {
  git -C "$root" worktree remove --force "$before" 2>/dev/null || true
  git -C "$root" worktree remove --force "$after" 2>/dev/null || true
  rmdir "$scratch" 2>/dev/null || true
}
trap cleanup EXIT
git -C "$root" worktree add --quiet --detach "$before" "$base"
git -C "$root" worktree add --quiet --detach "$after" "$base"

fixture=verification/behaviour-review/src/jvmMain/kotlin/actron/review/VersionComparison.kt
python3 - "$after/$fixture" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
before = path.read_bytes()
needle = b"        state.revision == (action as CurrentFound).revision\n"
assert before.count(needle) == 1, "The calibration guard changed; review this control."
path.write_bytes(before.replace(needle, needle.replace(b"==", b">="), 1))
PY
git -C "$after" add -- "$fixture"
test "$(git -C "$after" diff --cached --name-only)" = "$fixture"
test "$(git -C "$after" diff --cached --numstat)" = "$(printf '1\t1\t%s' "$fixture")"
candidate_tree=$(git -C "$after" write-tree)
test "$candidate_tree" != "$base_tree"
candidate=$(git -C "$after" -c user.name="Actron fixture calibration" -c user.email=fixture@localhost \
    commit-tree "$candidate_tree" -p "$base" -m 'Synthetic guard-drift control (not pushed)')
git -C "$after" checkout --quiet --detach "$candidate"
printf 'before %s %s\nafter  %s %s\n' "$base" "$base_tree" "$candidate" "$candidate_tree"
test "$(git -C "$before" rev-parse 'HEAD^{tree}')" = "$base_tree"
test "$(git -C "$after" rev-parse 'HEAD^{tree}')" = "$candidate_tree"

for checkout in "$before" "$after"; do
  (cd "$checkout" && ./gradlew :behaviour-review:exportSearchObservations)
done
export_rel=verification/behaviour-review/build/search-observation-export/search-observations.tsv
python3 - "$before" "$after" "$export_rel" <<'PY'
from pathlib import Path
import json
import sys
before_root, after_root, export_rel = map(Path, sys.argv[1:])
sys.path.insert(0, str(before_root / "scripts"))
from compare_search_observations import EXPECTED_STEPS, compare, read_observations
before = read_observations(before_root / export_rel)
after = read_observations(after_root / export_rel)
stale = ("stale-reply", "1", "350", "Found(1)")
assert all(before.get(key) is not None and after.get(key) is not None for key in EXPECTED_STEPS)
assert all(before[key] == after[key] for key in EXPECTED_STEPS if key != stale)
report = compare(before, after)
print(json.dumps(report, indent=2), flush=True)
assert report["status"] == "different"
assert report["missing"] == []
first = report["first_difference"]
assert (first["scenario"], first["step"], first["time-ms"], first["input"]) == stale
assert first["changes"]["guards"] == {
    "before": "reply-is-accepted:false",
    "after": "reply-is-accepted:true",
}
assert first["changes"]["outcome"] == {"before": "ignored:NoTransition", "after": "handled"}
assert first["changes"]["active"] == {"before": "pending", "after": "complete"}
PY

# Independently exercise exact reviewed differences on the two real exports.
# The strict/default detector and its positive assertion above remain unchanged.
python3 "$root/scripts/compare_search_observations.py" \
    "$before/$export_rel" "$after/$export_rel" \
    --expect "$root/scripts/fixtures/search-guard-drift-expected.json"
