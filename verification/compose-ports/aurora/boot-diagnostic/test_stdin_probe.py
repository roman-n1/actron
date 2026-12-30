import json
import selectors
import subprocess
import sys
import unittest
from unittest import mock

from stdin_probe import Result, diagnose, invoke


def result(data, rc=0, state="completed", stderr=b""):
    return Result(state, rc, data, stderr)


class StdinProbeTests(unittest.TestCase):
    def test_real_child_distinguishes_eof_from_open_pipe(self):
        # A controlled child checks for EOF but never consumes bytes from an
        # open pipe; the same binary is exercised in both modes.
        code = ("import os, select, sys; "
                "ready = select.select([sys.stdin], [], [], 0.1)[0]; "
                "print('x86_64') if not ready else None; "
                "assert not ready or os.read(0, 1) == b''")
        command = [sys.executable, "-c", code]
        self.assertEqual(invoke(command, False).fact()["stdout"], "empty")
        self.assertEqual(invoke(command, True).fact()["stdout"], "exact-x86-64")

    def test_timeout_and_output_limit(self):
        self.assertEqual(invoke([sys.executable, "-c", "import time; time.sleep(8)"],
                                True, seconds=0.1).state, "timeout")
        self.assertEqual(invoke([sys.executable, "-c", "print('X'*1000)"],
                                True, cap=32).state, "output-limit")
        self.assertEqual(invoke([sys.executable, "-c", "import sys; sys.stderr.write('X'*1000)"],
                                False, cap=32).state, "output-limit")

    def test_registration_fault_reaps_only_owned_child_and_closes_pipes(self):
        real_popen = subprocess.Popen
        real_selector = selectors.DefaultSelector
        owned = []
        unrelated = real_popen([sys.executable, "-c", "import time; time.sleep(8)"],
                               start_new_session=True)
        def captured(*args, **kwargs):
            child = real_popen(*args, **kwargs)
            owned.append(child)
            return child
        class FaultSelector:
            def __init__(self):
                self.inner = real_selector()
            def __enter__(self):
                return self
            def __exit__(self, *_):
                self.inner.close()
            def register(self, *_):
                raise OSError("synthetic selector registration failure")
        try:
            with mock.patch("stdin_probe.subprocess.Popen", side_effect=captured), \
                    mock.patch("stdin_probe.selectors.DefaultSelector", FaultSelector):
                with self.assertRaisesRegex(OSError, "synthetic selector registration failure"):
                    invoke([sys.executable, "-c", "import time; time.sleep(8)"], True)
            self.assertEqual(len(owned), 1)
            self.assertIsNotNone(owned[0].poll())
            self.assertTrue(all(stream.closed for stream in
                                (owned[0].stdin, owned[0].stdout, owned[0].stderr)))
            self.assertIsNone(unrelated.poll())
        finally:
            unrelated.terminate()
            unrelated.wait(timeout=2)
            for child in owned:
                if child.poll() is None:
                    child.kill()
                    child.wait(timeout=2)
                for stream in (child.stdin, child.stdout, child.stderr):
                    stream.close()

    def test_timeout_does_not_signal_unrelated_child(self):
        other = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(8)"],
                                 start_new_session=True)
        try:
            self.assertEqual(invoke([sys.executable, "-c", "import time; time.sleep(8)"],
                                    True, seconds=0.1).state, "timeout")
            self.assertIsNone(other.poll())
        finally:
            other.terminate()
            other.wait(timeout=2)

    def test_held_witness_requires_identity_and_sentinel(self):
        calls = []
        answers = iter([result(b""), result(b"x86_64\n"), result(b""),
                        result(b"ID=aurora\nVERSION_ID=5.2.1.200\n"),
                        result(b"ACTRON_BOOT_DIAGNOSTIC\n", 23)])
        def runner(command, hold):
            calls.append((command, hold))
            return next(answers)
        report = diagnose("/official/adt", "emulator-5.2.1.200", runner)
        self.assertEqual([hold for _, hold in calls], [False, True, False, True, True])
        self.assertEqual(report["identity_classification"], "guest-boot-verified")
        self.assertEqual(report["identity_mode"], "held")
        self.assertEqual(report["app_execution"], "not-tested")
        self.assertEqual(calls[0][0], ["/official/adt", "device", "exec", "-d", "emulator-5.2.1.200", "--", "uname", "-m"])

    def test_nonzero_and_empty_never_promoted(self):
        answers = iter([result(b"x86_64\n", 1), result(b"x86_64\n", 1), result(b""),
                        result(b"ID=aurora\nVERSION_ID=5.2.1\n"),
                        result(b"ACTRON_BOOT_DIAGNOSTIC\n", 23)])
        report = diagnose("/official/adt", "test", lambda *_: next(answers))
        self.assertEqual(report["identity_mode"], "none")
        self.assertEqual(report["identity_classification"], "guest-identity-unverified")

    def test_missing_sentinel_or_wrong_os_rejected(self):
        for os_data, marker, rc in ((b"ID=aurora\nVERSION_ID=5.2.1\n", b"", 0),
                                   (b"ID=notaurora\nVERSION_ID=5.2.1\n", b"ACTRON_BOOT_DIAGNOSTIC\n", 23)):
            answers = iter([result(b""), result(b"x86_64\n"), result(b""),
                            result(os_data), result(marker, rc)])
            report = diagnose("/official/adt", "test", lambda *_: next(answers))
            self.assertNotEqual(report["identity_classification"], "guest-boot-verified")

    def test_closed_recovery_not_attributed_to_held_pipe(self):
        answers = iter([result(b""), result(b""), result(b"x86_64\n"),
                        result(b"ID=aurora\nVERSION_ID=5.2.1\n"),
                        result(b"ACTRON_BOOT_DIAGNOSTIC\n", 23)])
        report = diagnose("/official/adt", "test", lambda *_: next(answers))
        self.assertEqual(report["identity_mode"], "closed")
        self.assertEqual(report["identity_classification"], "guest-boot-verified")

    def test_report_contains_no_raw_output_or_stderr(self):
        secret = b"private-credential-shaped-test-marker"
        answers = iter([result(secret, stderr=secret), result(secret), result(secret)])
        report = diagnose("/official/adt", "test", lambda *_: next(answers))
        self.assertNotIn(secret.decode(), json.dumps(report))


if __name__ == "__main__":
    unittest.main()
