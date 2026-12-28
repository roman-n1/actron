import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from scripts import mutation_diff


def mutant(source, cls, line, status, descriptor="()I"):
    node = ET.Element("mutation", {"status": status})
    for name, value in {
        "sourceFile": source, "mutatedClass": cls, "lineNumber": str(line),
        "description": "changed conditional boundary", "methodDescription": descriptor,
    }.items():
        ET.SubElement(node, name).text = value
    return node


class MutationDiffTest(unittest.TestCase):
    def test_postimage_ranges_and_deletion_boundary(self):
        diff = "@@ -8,0 +9,2 @@ fn\n+x\n+y\n@@ -16 +18,0 @@\n-z\n@@ -23 +24 @@\n+x"
        self.assertEqual({9, 10, 18, 19, 24}, mutation_diff.postimage_lines(diff))

    def test_real_git_diff_in_nested_kmp_module(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                return subprocess.check_output(["git", "-C", tmp, *args], text=True).strip()
            git("init", "-q")
            git("config", "user.email", "test@example.invalid")
            git("config", "user.name", "test")
            path = "examples/weather/shared/src/commonMain/kotlin/example/Signals.kt"
            f = root / path
            f.parent.mkdir(parents=True)
            f.write_text("package example\n\nfun score() = 1\n")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            f.write_text("package example\n\nfun score() = 2\n")
            native = "examples/weather/shared/src/iosMain/kotlin/example/Native.kt"
            n = root / native
            n.parent.mkdir(parents=True)
            n.write_text("package example\n\nfun native() = 1\n")
            test = root / "examples/weather/shared/src/jvmTest/kotlin/example/Test.kt"
            test.parent.mkdir(parents=True)
            test.write_text("package example\n\nfun case() = 1\n")
            git("add", ".")
            git("commit", "-qm", "changes")
            planned, unmeasured = mutation_diff.plan(root, base, "HEAD")
            self.assertEqual({"examples/weather/shared": {("example", "Signals.kt"): (path, {3})}}, dict(planned))
            self.assertEqual([(native, "platform-only")], unmeasured)

    def test_pilot_only_on_relevant_change(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                return subprocess.check_output(["git", "-C", tmp, *args], text=True).strip()
            git("init", "-q")
            git("config", "user.email", "test@example.invalid")
            git("config", "user.name", "test")
            component = root / mutation_diff.PILOT
            component.parent.mkdir(parents=True)
            component.write_text("package demo\nfun score() = 1\n")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            (root / "README.md").write_text("documentation")
            git("add", ".")
            git("commit", "-qm", "documentation")
            self.assertEqual({}, mutation_diff.plan(root, base, "HEAD", pilot_on_change=True)[0])
            runner = root / "scripts/mutation_diff.py"
            runner.parent.mkdir()
            runner.write_text("# runner")
            git("add", ".")
            git("commit", "-qm", "runner")
            targets, _ = mutation_diff.plan(root, base, "HEAD", pilot_on_change=True)
            self.assertEqual({"actron-statechart": {("demo", "TransitionCoverage.kt"):
                (mutation_diff.PILOT, None)}}, dict(targets))

    def test_gate_rejects_all_non_killed_changed_mutants(self):
        scope = {("demo", "Signals.kt"): ("source/Signals.kt", {7, 11})}
        old = mutant("Signals.kt", "demo.SignalsKt", 3, "SURVIVED")
        new = mutant("Signals.kt", "demo.SignalsKt", 7, "KILLED")
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / "mutations.xml"
            results = ET.Element("mutations")
            results.extend([old, new])
            ET.ElementTree(results).write(report)
            stats, failures = mutation_diff.review_report(report, scope)
            self.assertEqual({"KILLED": 1}, stats)
            self.assertEqual([], failures)
            for status in ("SURVIVED", "NO_COVERAGE", "TIMED_OUT", "RUN_ERROR", "UNKNOWN"):
                with self.subTest(status=status):
                    node = mutant("Signals.kt", "demo.SignalsKt", 11, status)
                    results.append(node)
                    ET.ElementTree(results).write(report)
                    stats, failures = mutation_diff.review_report(report, scope)
                    self.assertIn(f"source/Signals.kt:11 {status}", failures[0])
                    results.remove(node)

    def test_full_scope_and_missing_file(self):
        scope = {("demo", "Signals.kt"): ("source/Signals.kt", None),
                 ("demo", "Missing.kt"): ("source/Missing.kt", {2})}
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / "mutations.xml"
            results = ET.Element("mutations")
            results.extend([mutant("Signals.kt", "demo.SignalsKt", 3, "SURVIVED"),
                            mutant("Signals.kt", "demo.SignalsKt", 4, "SURVIVED",
                                   "(Landroidx/compose/runtime/Composer;)V")])
            ET.ElementTree(results).write(report)
            stats, failures = mutation_diff.review_report(report, scope)
            self.assertEqual({"SURVIVED": 1, "COMPOSE_RENDERING_NOT_MEASURED": 1}, stats)
            self.assertEqual(2, len(failures))
            self.assertIn("no PIT mutations", failures[1])

    def test_legacy_mutants_only_explicitly_report_zero_applicable(self):
        scope = {("demo", "Signals.kt"): ("source/Signals.kt", {7})}
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / "mutations.xml"
            results = ET.Element("mutations")
            results.append(mutant("Signals.kt", "demo.SignalsKt", 3, "SURVIVED"))
            ET.ElementTree(results).write(report)
            stats, failures = mutation_diff.review_report(report, scope)
            self.assertEqual({"FILES_WITH_ZERO_APPLICABLE_MUTANTS": 1}, stats)
            self.assertEqual([], failures)

    def test_empty_report_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / "mutations.xml"
            report.write_text("<mutations/>")
            with self.assertRaises(ValueError):
                mutation_diff.review_report(report, {})

    @unittest.skipUnless(shutil.which("javac"), "JDK needed for class-file identity fixture")
    def test_class_selection_reads_source_file_instead_of_guessing_class_name(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "Signals.java"
            source.write_text("package demo; class UnrelatedClassName { static class Nested {} }")
            subprocess.run(["javac", "-d", tmp, str(source)], check=True)
            selected = mutation_diff.find_classes(root, {("demo", "Signals.java"): ("Signals.java", None)})
            self.assertEqual(["demo.UnrelatedClassName", "demo.UnrelatedClassName$Nested"], selected)

    def test_shared_observation_wire_fixture_is_reported_as_unmeasured(self):
        module = "examples/weather/debugTools"
        prefix = module + "/src/"
        names = ("OfflineObservationWire.kt", "OfflineWeatherObservationPipe.kt",
                 "OfflineWeatherObservationView.kt", "OfflineWeatherViewerRouter.kt",
                 "OfflineWeatherMessageSession.kt")
        paths = []
        for name in names:
            suffix = "/kotlin/actron/example/weather/app/debug/" + name
            path = prefix + "observationWire" + suffix
            paths.append(path)
            self.assertEqual((module, "verification-only (test and opt-in debug fixture)"),
                             mutation_diff.classify(path))
            self.assertEqual((module, "jvm"), mutation_diff.classify(prefix + "commonMain" + suffix))
        browser_path = prefix + "browserWitness/kotlin/actron/example/weather/app/debug/ViewerControlProbe.kt"
        paths.append(browser_path)
        self.assertEqual((module, "verification-only (test and opt-in debug fixture)"),
                         mutation_diff.classify(browser_path))
        self.assertEqual((module, "jvm"), mutation_diff.classify(browser_path.replace("browserWitness", "commonMain")))
        with self.assertRaises(ValueError):
            mutation_diff.classify(browser_path.replace("ViewerControlProbe.kt", "Unknown.kt"))
        with self.assertRaises(ValueError):
            mutation_diff.classify(paths[0].replace(names[0], "Unknown.kt"))
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def git(*args):
                return subprocess.check_output(["git", "-C", tmp, *args], text=True).strip()
            git("init", "-q")
            git("config", "user.email", "test@example.invalid")
            git("config", "user.name", "test")
            git("commit", "--allow-empty", "-qm", "base")
            base = git("rev-parse", "HEAD")
            for path in paths:
                fixture = root / path
                fixture.parent.mkdir(parents=True, exist_ok=True)
                fixture.write_text("package actron.example.weather.app.debug\n")
            git("add", ".")
            git("commit", "-qm", "fixture")
            planned, unmeasured = mutation_diff.plan(root, base, "HEAD")
            self.assertEqual({}, dict(planned))
            self.assertEqual([(path, "verification-only (test and opt-in debug fixture)")
                              for path in sorted(paths)], unmeasured)

    def test_unknown_source_set_in_measured_module_fails(self):
        with self.assertRaises(ValueError):
            mutation_diff.classify("actron-statechart/src/futureMain/kotlin/example/Future.kt")


if __name__ == "__main__":
    unittest.main()
