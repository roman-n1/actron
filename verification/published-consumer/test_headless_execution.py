import subprocess
import tempfile
import unittest
from pathlib import Path

from verify_headless_execution import verify

ROOT = Path(__file__).resolve().parents[2]
HELPER = ROOT / "scripts" / "published-consumer-headless.sh"
COUNTER = ("dispatchesThroughPublishedMachineStore", "dispatchesAndLogsThroughPublishedMachineStore")
DECOMPOSE = "retainsMachineAcrossComponentsAndClosesItWithKeeper"


def select(config, target):
    return subprocess.run(
        ["bash", "-c", 'source "$1"; select_headless_consumer "$2" "$3" || exit; printf "%s\\n" "${TASKS[@]}" "${HEADLESS_MODULES[@]}"', "bash", HELPER.relative_to(ROOT).as_posix(), target, config],
        cwd=ROOT, capture_output=True, text=True,
    )


class HeadlessSelectionTest(unittest.TestCase):
    def test_windows_crlf_selects_execution_and_clean_modules(self):
        result = select("MingwX64 test\r\nactron-statechart actron-test\r", "mingwX64")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [":headless:mingwX64Test", "actron-statechart", "actron-test"])

    def test_compile_mode(self):
        result = select("LinuxArm64 compile\nactron-statechart", "linuxArm64")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [":headless:compileTestKotlinLinuxArm64", "actron-statechart"])

    def test_unknown_mode_is_not_a_compile_success(self):
        self.assertNotEqual(select("MingwX64 unexpected\nactron-statechart", "mingwX64").returncode, 0)


class HeadlessExecutionTest(unittest.TestCase):
    def write(self, root, task, names, outcome=""):
        path = root / task
        path.mkdir(parents=True, exist_ok=True)
        cases = "".join(f'<testcase name="{name}[target]" classname="Published"/>' for name in names)
        if outcome:
            cases = cases.replace("/>", f"><{outcome}/></testcase>", 1)
        (path / "TEST-Published.xml").write_text(f"<testsuite>{cases}</testsuite>")

    def test_mingw_requires_both_counter_tests(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            self.write(root, "mingwX64Test", COUNTER)
            self.assertEqual(verify(root, "mingwX64"), 2)

    def test_missing_and_wrong_task_reports_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            with self.assertRaises(ValueError):
                verify(root, "mingwX64")
            self.write(root, "linuxX64Test", (*COUNTER, DECOMPOSE))
            with self.assertRaises(ValueError):
                verify(root, "mingwX64")

    def test_partial_skipped_failed_duplicate_rejected(self):
        for names, outcome in [(COUNTER[:1], ""), (COUNTER, "skipped"), (COUNTER, "failure"), (COUNTER, "error"), ((COUNTER[0], COUNTER[0]), "")]:
            with self.subTest(names=names, outcome=outcome), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                self.write(root, "mingwX64Test", names, outcome)
                with self.assertRaises(ValueError):
                    verify(root, "mingwX64")

    def test_decompose_required_on_native_host(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            self.write(root, "macosArm64Test", COUNTER)
            with self.assertRaises(ValueError):
                verify(root, "macosArm64")
            self.write(root, "macosArm64Test", (*COUNTER, DECOMPOSE))
            self.assertEqual(verify(root, "macosArm64"), 3)

    def test_wasi_node_report(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            self.write(root, "wasmWasiNodeTest", COUNTER)
            self.assertEqual(verify(root, "wasmWasi"), 2)

if __name__ == "__main__":
    unittest.main()
