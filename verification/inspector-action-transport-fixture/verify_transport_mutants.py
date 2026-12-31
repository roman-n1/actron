"""Named actual-host security mutation controls, disposable fixture copies only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

from materialize_runtime import CHECKOUT, FIXTURE, git, private_root

CONTROLLER = "fixtures/src/jvmMain/kotlin/actron/developer/action/ProtectedActionSession.kt"
CONNECTION = "fixtures/p0-overlays/ProtectedConsumerSession.kt"
MUTANTS = (
    ("mislabel-discarded-wire", CONTROLLER,
     'put("status", "discarded")\n                        attribution(result.attribution)\n                        put("reason", result.reason.name)',
     'put("status", "unknown")\n                        attribution(result.attribution)\n                        put("processing", "Unknown")',
     "unexpected terminal receipt"),

    ("selected-revoke-not-terminal", CONTROLLER,
     "if (abort) {\n            // Terminal at the same authority cut: no new grant can appear before transport abort.\n            terminal = true\n            readInstances.clear()\n        }",
     "// Mutated copy leaves a selected-revoke window before the socket abort.",
     "selected revoke allowed regrant before abort"),

    ("stale-queue-grant", CONTROLLER,
     "current.binding.revoke(current.grant)",
     "if (current.generation != 2) current.binding.revoke(current.grant)",
     "revoked preparation admitted after authority cut"),
    ("unguarded-peer-reply", CONTROLLER,
     "val current = active\n            if (reply !is ActionReply.Guarded",
     "val current = active\n            if (reply is ActionReply.Guarded && (terminal || current !is GrantState.Active || current.generation != reply.generation)) return@synchronized reply.value\n            if (reply !is ActionReply.Guarded",
     "peer response not neutral after revoke"),
    ("send-abort-omitted", CONNECTION,
     "if (actions.ownerRevokeWrite()) closeTransport()",
     "actions.ownerRevokeWrite()",
     "peer received protected bytes after abort"),
    ("read-publication-resurrects", CONTROLLER,
     "it in bindings && it !in revokedReads",
     "it in bindings",
     "read revoke resurrected by attachment publication"),
    ("sdk-cancel-keeps-connection", "action_mcp.py",
     "# Do not wait for the worker lock: EOF invalidates actual Store authority first.\n            self.close()",
     "# Mutated test copy: leave socket open after cancellation.",
     "MCP cancellation left write active"),
)


def require(condition, msg):
    if not condition:
        raise ValueError(msg)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("guard-jar", "normal-runtime", "normal-sources", "mcp-python"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--only", action="append", choices=[mutation[0] for mutation in MUTANTS])
    args = parser.parse_args()
    guard, normal, sources, python = (path.absolute() for path in (args.guard_jar, args.normal_runtime, args.normal_sources, args.mcp_python))
    revision = git("rev-parse", "HEAD").decode().strip()
    for label, relative, before, after, expected in MUTANTS:
        if args.only and label not in args.only:
            continue
        with tempfile.TemporaryDirectory(prefix="inspector-action-transport-mutation-", dir=FIXTURE.parent) as temp:
            mutant = Path(temp)
            shutil.copytree(FIXTURE, mutant, dirs_exist_ok=True,
                            ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin", "__pycache__"))
            target = mutant / relative
            original = target.read_text()
            require(original.count(before) == 1, f"Mutation anchor changed: {label}")
            target.write_text(original.replace(before, after))
            if relative.startswith("fixtures/p0-overlays/"):
                manifest = mutant / "fixtures/p0-overlays/manifest.json"
                pins = json.loads(manifest.read_text())
                pins[target.name]["replacement"] = hashlib.sha256(target.read_bytes()).hexdigest()
                manifest.write_text(json.dumps(pins, indent=2, sort_keys=True) + "\n")
            output = subprocess.check_output(["python3", str(mutant / "materialize_runtime.py"),
                                              "--revision", revision, "--actions"], text=True)
            snapshot = private_root(Path(output.strip()))
            try:
                command = [str(CHECKOUT / "gradlew"), "-p", str(mutant), "--offline", "--max-workers=2", "--no-parallel",
                           "--no-configuration-cache", ":host:verifyProtectedActionTransport", "-Pfixture.actions=on",
                           "-Pfixture.revision=" + revision, "-Pfixture.sourceRoot=" + str(snapshot),
                           "-Pfixture.guardJar=" + str(guard), "-Pfixture.normalRuntimeJar=" + str(normal),
                           "-Pfixture.normalSourcesJar=" + str(sources), "-Pfixture.mcpPython=" + str(python)]
                process = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180,
                                         env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"})
                require(process.returncode != 0 and expected in process.stdout and
                        "Task :host:verifyProtectedActionTransport FAILED" in process.stdout and
                        "AssertionError" in process.stdout,
                        f"Mutation did not fail through named real transport witness: {label}\n{process.stdout}")
                print(f"TRANSPORT_MUTANT_KILLED:{label}:{expected}", flush=True)
            finally:
                shutil.rmtree(snapshot)


if __name__ == "__main__":
    main()
