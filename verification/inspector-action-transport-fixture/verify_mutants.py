"""Run seven named source mutations in a disposable standalone fixture, never ordinary sources."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from materialize_runtime import CHECKOUT, FIXTURE, git, private_root

AUTHORITY = "fixtures/src/commonMain/kotlin/actron/developer/action/DebugActionAuthority.kt"
RECEIPT = "fixtures/src/commonMain/kotlin/actron/statechart/machine/ReceiptCompletion.kt"
MUTANTS = (
    ("fabricated-startup-attribution", RECEIPT,
     "return MachineTerminalReceipt.Unknown(id, processing)",
     "return MachineTerminalReceipt.Unknown(if (id is InputId) id else InputId(1L), processing)",
     "fabricated dispatch attribution"),
    ("fatal-masked-by-cleanup", "fixtures/overlays/MachineStore.kt",
     "if (failure is Exception && cleanup !is Exception) propagated = cleanup",
     "throw cleanup",
     "fatal handoff masked by cleanup"),

    ("wrong-instance", AUTHORITY,
     "selected == instance && sequence in 1..MAX_REQUESTS && current.next == sequence",
     "sequence in 1..MAX_REQUESTS && current.next == sequence",
     "wrong instance admitted"),
    ("acceptance-exception-escapes", "fixtures/overlays/MachineStore.kt",
     "} catch (_: Exception) {\n            // The Store's own exception policy",
     "} catch (failure: Exception) {\n            throw failure\n            // The Store's own exception policy",
     "accepted receipt escaped as raw application exception"),

    ("external-precheck-only", AUTHORITY,
     """            if (!allowed(grant, selected, sequence)) return@locked ReceiptAdmission.Denied
            val current = state
            check(current is State.Active)
            // Every authorized final attempt consumes its sequence, including bounded rejection.
            // The grant expires at a finite high-water mark, so eviction cannot permit replay.
            current.next++""",
     """            val current = state
            if (current is State.Active) current.next++""",
     "stale grant admitted after revocation"),
    ("ignore-sequence", AUTHORITY,
     "selected == instance && sequence in 1..MAX_REQUESTS && current.next == sequence",
     "selected == instance && sequence in 1..MAX_REQUESTS",
     "out-of-order request admitted"),
    ("committed-cancelled-is-discarded", RECEIPT,
     "if (id is InputId && committed is CommitEvidence.Observed) return MachineTerminalReceipt.Committed(id, committed.revision, processing)",
     """if (id is InputId && committed is CommitEvidence.Observed) {
            if (processing == ReceiptProcessing.Cancelled) return MachineTerminalReceipt.Discarded(id, actron.developer.action.ReceiptDiscard.StoreClosed)
            return MachineTerminalReceipt.Committed(id, committed.revision, processing)
        }""",
     "committed cancellation relabeled"),
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("guard-jar", "normal-runtime", "normal-sources"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    guard, normal, sources = (path.resolve(strict=True) for path in (args.guard_jar, args.normal_runtime, args.normal_sources))
    revision = git("rev-parse", "HEAD").decode().strip()
    for label, relative, before, after, expected in MUTANTS:
        with tempfile.TemporaryDirectory(prefix="inspector-action-mutation-", dir=FIXTURE.parent) as temp:
            mutant = Path(temp)
            shutil.copytree(FIXTURE, mutant, dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin", "__pycache__"))
            target = mutant / relative
            original = target.read_text()
            require(original.count(before) == 1, f"Mutation anchor changed: {label}")
            target.write_text(original.replace(before, after))
            if relative.startswith("fixtures/overlays/"):
                manifest = mutant / "fixtures/overlays/manifest.json"
                pins = json.loads(manifest.read_text())
                pins[target.name]["replacement"] = hashlib.sha256(target.read_bytes()).hexdigest()
                manifest.write_text(json.dumps(pins, indent=2) + "\n")
            output = subprocess.check_output(["python3", str(mutant / "materialize_runtime.py"),
                                              "--revision", revision, "--actions"], text=True)
            snapshot = private_root(Path(output.strip()))
            try:
                command = [str(CHECKOUT / "gradlew"), "-p", str(mutant), "--offline", "--max-workers=2", "--no-parallel",
                           "--no-configuration-cache", ":host:verifyPackagedRuntime", "-Pfixture.actions=on",
                           "-Pfixture.revision=" + revision, "-Pfixture.sourceRoot=" + str(snapshot),
                           "-Pfixture.guardJar=" + str(guard), "-Pfixture.normalRuntimeJar=" + str(normal),
                           "-Pfixture.normalSourcesJar=" + str(sources)]
                process = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180,
                                         env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"})
                require(process.returncode != 0 and expected in process.stdout and "Actual atomic action witness failed" in process.stdout,
                        f"Mutation did not fail through its named actual action witness: {label}\n{process.stdout}")
                print(f"MUTANT_KILLED:{label}:{expected}", flush=True)
            finally:
                shutil.rmtree(snapshot)


if __name__ == "__main__":
    main()
