"""Exercise the isolated action wrapper's real input/CI-option boundary, without Gradle."""

import os
import py_compile
import shlex
import sys
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

WRAPPER = Path(__file__).with_name("verify_checkout_protected_actions.sh")


class ProtectedCheckoutInputsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="actron-protected-inputs-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.git("init", "-q")
        self.write(".gitignore", "build/\n__pycache__/\n.venv/\n")
        self.path = self.root / "scripts/verify_checkout_protected_actions.sh"
        self.path.parent.mkdir()
        shutil.copyfile(WRAPPER, self.path)
        self.path.chmod(0o700)
        self.stub("sdk-python", "exit 0")
        self.stub("gradlew", "echo ROOT_BUILD_REACHED; exit 41")
        self.write("verification/nullability-guard/src/main/java/Guard.java", "// fixture\n")
        self.write("tooling/actron-mcp/witness_cache.py", "VALUE = 'source'\n")
        self.git("add", ".")
        self.git("-c", "user.name=Local witness", "-c", "user.email=witness@localhost",
                 "-c", "commit.gpgsign=false", "commit", "-qm", "fixture")

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.root), *args])

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return path

    def stub(self, name, statement):
        self.write(name, "#!/bin/bash\n" + statement + "\n").chmod(0o700)

    def invoke(self, *options, ci="false"):
        return subprocess.run(["bash", str(self.path), str(self.root / "sdk-python"), *options],
                              cwd=self.root, env={**os.environ, "CI": ci},
                              text=True, capture_output=True, timeout=10)

    def assert_rejection(self, result, marker):
        self.assertEqual(2, result.returncode, result.stdout + result.stderr)
        self.assertIn(marker, result.stderr)
        self.assertNotIn("ROOT_BUILD_REACHED", result.stdout)

    def test_ignored_authored_kotlin_and_untracked_python_are_denied(self):
        path = self.write("actron-statechart/src/commonMain/kotlin/build/Drift.kt", "// ignored but authored\n")
        self.assertTrue(self.git("check-ignore", str(path)))
        self.assert_rejection(self.invoke(), "Untracked protected source input")
        path.unlink()
        self.write("tooling/actron-mcp/display_source/__init__.py", "# shadow\n")
        self.assert_rejection(self.invoke(), "Untracked protected source input")

    def test_actual_compiler_guard_sources_cannot_drift(self):
        self.write("verification/nullability-guard/src/main/java/Guard.java", "// changed fixture\n")
        self.assert_rejection(self.invoke(), "Tracked protected source input differs from HEAD")

    def test_explicit_generated_paths_do_not_block_offline_root_build(self):
        self.write("actron-statechart/build/generated/Output.kt", "// generated outside source\n")
        self.write("tooling/actron-mcp/__pycache__/cache.pyc", "cache\n")
        self.write("tooling/actron-mcp/.venv/lib/installed.py", "# installed\n")
        result = self.invoke()
        self.assertEqual(41, result.returncode, result.stdout + result.stderr)
        self.assertIn("ROOT_BUILD_REACHED", result.stdout)

    def test_valid_existing_bytecode_cannot_replace_pinned_source(self):
        source = self.root / "tooling/actron-mcp/witness_cache.py"
        original = source.read_text()
        forged = "VALUE = 'forged'\n"
        self.assertEqual(len(original), len(forged))
        source.write_text(forged)
        stamp = source.stat()
        cached = source.parent / "__pycache__" / f"witness_cache.{sys.implementation.cache_tag}.pyc"
        cached.parent.mkdir()
        py_compile.compile(str(source), cfile=str(cached), doraise=True,
                           invalidation_mode=py_compile.PycInvalidationMode.TIMESTAMP)
        source.write_text(original)
        os.utime(source, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
        self.assertEqual(b"", self.git("diff", "HEAD", "--", str(source)))
        env = dict(os.environ)
        env.pop("PYTHONPYCACHEPREFIX", None)
        ordinary = subprocess.check_output([sys.executable, "-B", "-c",
                                            "import witness_cache; print(witness_cache.VALUE)"],
                                           cwd=source.parent, env=env, text=True)
        self.assertEqual("forged", ordinary.strip())
        probe = ("import sys, os, pathlib, witness_cache; "
                 "assert sys.dont_write_bytecode; "
                 "assert sys.pycache_prefix == os.environ['PYTHONPYCACHEPREFIX']; "
                 "assert not list(pathlib.Path(sys.pycache_prefix).iterdir()); "
                 "assert witness_cache.VALUE == 'source'; print('PINNED_SOURCE_ONLY')")
        self.stub("sdk-python", "cd " + shlex.quote(str(source.parent)) + " && "
                  + shlex.quote(sys.executable) + " -c " + shlex.quote(probe))
        result = self.invoke()
        self.assertEqual(41, result.returncode, result.stdout + result.stderr)
        self.assertIn("PINNED_SOURCE_ONLY", result.stdout)
        self.assertIn("ROOT_BUILD_REACHED", result.stdout)

    def test_prewarm_is_rejected_outside_ci_and_repeated_options_fail(self):
        self.assert_rejection(self.invoke("--ci-prewarm"), "Prewarm is CI-only")
        self.assert_rejection(self.invoke("--ci-prewarm", "--ci-prewarm", ci="true"), "Prewarm is CI-only")
        self.assert_rejection(self.invoke("--mutations", "--mutations"), "Duplicate witness option")


if __name__ == "__main__":
    unittest.main()
