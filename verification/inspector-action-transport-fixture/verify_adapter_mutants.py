"""Named adapter unit mutation tests, never modify normal source."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

FIXTURE = Path(__file__).resolve().parent
MUTANTS = (
    ("close-vs-connect-resurrect", 'if self.state == "connecting":', 'if self.state in {"connecting", "closed"}:',
     "test_close_while_selected_connect_blocks"),
    ("malformed-reason-type", 'type(data.get("reason")) is str and data["reason"] in allowed',
     'data["reason"] in allowed', "test_malformed_receipt_types_fail_closed"),
    ("malformed-both-guards", 'type(data.get("reason")) is str and data["reason"] in allowed',
     'data["reason"] in allowed', "test_malformed_receipt_types_fail_closed"),
    ("transport-error-called-denied", 'return {"status": "unknown_delivery"}\n            finally:',
     'return {"status": "denied"}\n            finally:', "test_actual_eof_is_not_machine_admission_rejection"),
)


def main():
    for label, before, after, test in MUTANTS:
        with tempfile.TemporaryDirectory(prefix="inspector-action-adapter-mutation-", dir=FIXTURE.parent) as temp:
            path = Path(temp)
            for name in ("action_mcp.py", "test_action_source.py", "p0-python-pins.json"):
                shutil.copyfile(FIXTURE / name, path / name)
            source = path / "action_mcp.py"
            original = source.read_text()
            assert original.count(before) == 1, label
            mutated = original.replace(before, after)
            if label == "malformed-both-guards":
                mutated = mutated.replace("except (OSError, ValueError, TypeError, RecursionError):", "except (OSError, ValueError, RecursionError):")
            source.write_text(mutated)
            result = subprocess.run([sys.executable, "-B", "-m", "unittest", "-v",
                                     "test_action_source.AdapterTest." + test],
                                    cwd=path, text=True, capture_output=True, timeout=30)
            output = result.stdout + result.stderr
            if label == "malformed-reason-type":
                # Outer parser catch is independent; merely removing type check remains safe.
                # This mutation is intentionally a two-layer defence demonstration, not claimed killed.
                assert result.returncode == 0, output
                print("ADAPTER_DEFENSE_IN_DEPTH:" + label, flush=True)
                continue
            assert result.returncode != 0 and ("FAIL:" in output or "ERROR:" in output) and test in output, output
            print("ADAPTER_MUTANT_KILLED:" + label, flush=True)


if __name__ == "__main__":
    main()
