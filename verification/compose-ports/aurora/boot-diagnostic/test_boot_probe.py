import socket
import os
import subprocess
import tempfile
from pathlib import Path
import threading
import unittest
from unittest.mock import patch
from boot_probe import classify, probe_ssh, valid_os_release, display_classification, display_dimensions


class BootProbeTest(unittest.TestCase):
    def test_refused(self):
        server = socket.socket(); server.bind(("127.0.0.1", 0)); port = server.getsockname()[1]
        server.close()
        with patch("socket.create_connection", side_effect=ConnectionRefusedError):
            self.assertEqual("refused", probe_ssh("127.0.0.1", port, .3))

    def serve(self, data):
        with socket.socket() as server:
            server.bind(("127.0.0.1", 0)); server.listen(1); port = server.getsockname()[1]
            def handle():
                conn, _ = server.accept()
                with conn:
                    conn.sendall(data)
            worker = threading.Thread(target=handle); worker.start()
            try: return probe_ssh("127.0.0.1", port, .5)
            finally: worker.join(1)

    def test_tcp_without_ssh(self):
        self.assertEqual("tcp-no-ssh", self.serve(b"HTTP/1.1 200 OK\r\n"))
        self.assertEqual("tcp-no-ssh", self.serve(b"not SSH-2.0-fake\r\n"))

    def test_silent_peer_times_out(self):
        with socket.socket() as server:
            server.bind(("127.0.0.1", 0)); server.listen(1); port = server.getsockname()[1]
            release = threading.Event()
            def handle():
                conn, _ = server.accept()
                with conn: release.wait(1)
            worker = threading.Thread(target=handle); worker.start()
            try: self.assertEqual("tcp-no-ssh", probe_ssh("127.0.0.1", port, .1))
            finally: release.set(); worker.join(1)

    def test_actual_banner_only_classification_not_content(self):
        self.assertEqual("ssh-banner", self.serve(b"SSH-2.0-OpenSSH_9.6\r\n"))

    def test_ssh_but_empty_adt(self):
        self.assertEqual("ssh-ready-adt-empty", classify(True, ["ssh-banner"], b"", b"", b"", 0))

    def test_exact_guest_and_semantics(self):
        self.assertEqual("guest-boot-verified", classify(True, ["ssh-banner"], b"x86_64\n",
            b'NAME="Aurora"\nVERSION="5.2.1.200"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23))
        self.assertEqual("guest-boot-verified", classify(True, ["ssh-banner"], b"x86_64\r\n",
            b'NAME="Aurora"\r\nVERSION="5.2.1.200"\r\n', b"ACTRON_BOOT_DIAGNOSTIC\r\n", 23, True))

    def test_false_identity(self):
        self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
            b'NAME="Ubuntu"\nVERSION="24.04"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23))
        self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"banner\nx86_64\n",
            b'NAME="Aurora"\nVERSION="5.2.1.200"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23))
        self.assertEqual("guest-command-semantics-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
            b'NAME="Aurora"\nVERSION="5.2.1.200"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 0))
        self.assertEqual("no-owned-forwarder", classify(False, ["ssh-banner"], b"x86_64\n",
            b'NAME="Aurora"\nVERSION="5.2.1.200"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23))

    def test_os_name_cannot_match_an_unrelated_line(self):
        self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
            b'NAME=Ubuntu\nOTHER=Aurora\nVERSION=5.2.1.200\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23))

    def test_aurora_and_version_prefixes_are_not_substrings(self):
        for release in (b'NAME="NotAuroraFake"\nVERSION="5.2.1.200"\n',
                        b'NAME="Aurora"\nVERSION="15.2.1"\n',
                        b'NAME="Aurora"\nVERSION="5.2.1fake"\n'):
            with self.subTest(release=release):
                self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
                    release, b"ACTRON_BOOT_DIAGNOSTIC\n", 23))

    def test_conflicting_identity_keys_rejected(self):
        for release in (b'NAME="Aurora"\nNAME="Ubuntu"\nVERSION="5.2.1.200"\n',
                        b'NAME="Aurora"\nVERSION="5.2.1.200"\nVERSION="15.2.1"\n',
                        b'NAME="Aurora"\nID=ubuntu\nVERSION="5.2.1.200"\n',
                        b'NAME="Aurora"\nVERSION="5.2.1.200"\nVERSION_ID=24.04\n'):
            with self.subTest(release=release):
                self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
                    release, b"ACTRON_BOOT_DIAGNOSTIC\n", 23))

    def test_actual_display_capture_does_not_export_next_line_password(self):
        here = Path(__file__).resolve().parent
        source = (here / "verify_boot.sh").read_text()
        start = source.index("capture_display() {")
        end = source.index("\n# Vendor status", start)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ("bin", "work", "out", "work/capture"):
                (root / name).mkdir()
            stubs = {"import": 'printf synthetic > "$3"', "identify": 'printf "1280x1800\\n"',
                     "tesseract": 'printf "Password\\nshort-pass-123\\nAurora OS\\n"'}
            for name, body in stubs.items():
                path = root / "bin" / name
                path.write_text("#!/usr/bin/env bash\n" + body + "\n"); path.chmod(0o755)
            fixture = root / "execute.sh"
            fixture.write_text('set -euo pipefail\nsource "$1/../actron/aurora-guest-witness-support.sh"\n'
                'here="$1"; work="$2/work"; out="$2/out"\n' + source[start:end] + '\ncapture_display fixture\n')
            subprocess.run(["bash", str(fixture), str(here), str(root)], check=True,
                           env={**os.environ, "PATH": str(root / "bin") + os.pathsep + os.environ["PATH"]})
            public = b"".join(file.read_bytes() for file in (root / "out").iterdir())
            self.assertNotIn(b"short-pass-123", public)
            self.assertNotIn(b"Password", public)
            self.assertIn(b"login-or-password-prompt", public)
            self.assertIn(b"1280x1800", public)
            private = b"".join(file.read_bytes() for file in (root / "work/capture").iterdir())
            self.assertIn(b"short-pass-123", private)

    def test_finite_release_grammar_and_consistent_versions(self):
        self.assertTrue(valid_os_release(b'ID=aurora\nVERSION_ID=5.2.1\nNAME="Aurora OS"\nVERSION="5.2.1.200"\nPRETTY_NAME="Aurora OS 5.2.1.200"\n'))
        for malformed in (b'NAME="Aurora\nVERSION=5.2.1\n',
                          b'NAME =Aurora\nVERSION=5.2.1\n',
                          b'NAME=Aurora OS\nVERSION=5.2.1\n',
                          b'NAME=Aurora\nVERSION=5.2.10\n',
                          b'ID=aurora\nVERSION=5.2.1.200\nVERSION_ID=5.2.1.100\n',
                          b'ID=aurora\nID=aurora\nVERSION=5.2.1\n',
                          b'ID=aurora\nVERSION=5.2.1\n' + b'X'*16384):
            with self.subTest(malformed=malformed[:128]):
                self.assertFalse(valid_os_release(malformed))

    def test_display_output_is_fixed_vocabulary(self):
        self.assertEqual("no-recognized-text", display_classification(b"short-pass-123"))
        self.assertEqual("ocr-unavailable", display_classification(b"a"*8193))
        self.assertEqual("unavailable", display_dimensions(b"1280x1800\nshort-pass-123\n"))
        self.assertEqual("unavailable", display_dimensions(b"9999x9999\n"))
        self.assertEqual("1280x1800", display_dimensions(b"1280x1800\n"))

    def test_nonzero_arch_rejected(self):
        self.assertEqual("guest-identity-rejected", classify(True, ["ssh-banner"], b"x86_64\n",
            b'NAME="Aurora"\nVERSION="5.2.1.200"\n', b"ACTRON_BOOT_DIAGNOSTIC\n", 23, arch_rc=7))

    def test_no_external_address(self):
        with self.assertRaises(ValueError): probe_ssh("192.0.2.1", 2223)


if __name__ == "__main__": unittest.main()
