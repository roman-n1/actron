"""Independent subprocess acceptance of the actual checkout finite audit CLI."""
import argparse
import json
import subprocess


def verify(java, classpath):
    def run(*arguments, code=0):
        process = subprocess.run(
            [java, "-cp", classpath, "actron.review.FiniteAuditCli", *arguments],
            capture_output=True, text=True, timeout=30,
        )
        assert process.returncode == code, (arguments, process.returncode, process.stderr[:500])
        return json.loads(process.stdout)

    assert run("compare", "loading1", "loading2", code=1) == {
        "mode": "finite_model_audit", "fixture": "finite-revision-contract",
        "left": "loading1", "right": "loading2", "kind": "distinguished",
        "inputs": ["Found(1)"], "difference": "StepObservation",
    }

    report = run("audit")
    assert report == {
        "mode": "finite_model_audit", "fixture": "finite-revision-contract",
        "inputs": ["Begin(1)", "Begin(2)", "Found(1)", "Found(2)"],
        "reachable": ["idle", "loading1", "loading2", "done1", "done2"],
        "unreachable": ["outside-entry"],
        "equivalence_classes": [["idle"], ["loading1"], ["loading2"], ["done1", "done2"]],
        "paths": [
            {"state": "idle", "entry": "idle", "inputs": []},
            {"state": "loading1", "entry": "idle", "inputs": ["Begin(1)"]},
            {"state": "loading2", "entry": "idle", "inputs": ["Begin(2)"]},
            {"state": "done1", "entry": "idle", "inputs": ["Begin(1)", "Found(1)"]},
            {"state": "done2", "entry": "idle", "inputs": ["Begin(2)", "Found(2)"]},
        ],
    }
    assert run("compare", "done1", "done2") == {
        "mode": "finite_model_audit", "fixture": "finite-revision-contract",
        "left": "done1", "right": "done2", "kind": "equivalent",
    }
    difference = run("compare", "idle", "done1", code=1)
    assert difference["inputs"] == [] and difference["difference"] == "StateObservation"
    assert run("compare", "PRIVATE-UNKNOWN", "loading2", code=2) == {"error": "unknown_configuration"}
    assert run("compare", "idle", code=2) == {"error": "invalid_arguments"}
    print("Finite audit CLI: actual Machine table, exact paths, equivalent modes, shortest counterexample and rejection")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--java", required=True)
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    verify(args.java, args.classpath)


if __name__ == "__main__":
    main()
