#!/usr/bin/env python3
"""Gate PIT outcomes on changed JVM lines, with an explicit full-component pilot."""

import argparse
from collections import Counter, defaultdict
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET

if __package__:
    from .jvm_source_file import identity
else:
    from jvm_source_file import identity


# Only projects with a JVM test task and Kotlin JVM output. Platform-specific
# and verification/tooling sources are reported separately, never counted as killed.
JVM_MODULES = {name: ":" + name for name in (
    "actron-statechart", "actron-test", "actron-timetravel", "actron-timetravel-compose",
    "actron-compose", "actron-decompose", "actron-persistence", "actron-diagnostics-sdk",
)}
JVM_MODULES.update({
    "examples/weather/shared": ":weather:shared",
    "examples/weather/debugTools": ":weather:debugTools",
})
JVM_SOURCE_SETS = {"commonMain", "jvmMain", "jvmAndroidMain", "jvmSharedMain"}
PLATFORM_SETS = {"androidMain", "iosMain", "appleMain", "linuxMain", "mingwMain", "nativeMain",
                 "posixMain", "noFileSystemMain", "jsMain", "wasmJsMain", "wasmWasiMain",
                 "webMain", "nativeFileMain", "macosMain", "tvosMain", "watchosMain"}
PILOT = "actron-statechart/src/commonMain/kotlin/actron/statechart/machine/TransitionCoverage.kt"
PILOT_TRIGGER_PATHS = {
    PILOT,
    PILOT.replace("/commonMain/", "/commonTest/").replace(".kt", "Test.kt"),
    "scripts/mutation_diff.py", "scripts/jvm_source_file.py", "gradle/mutation-diff.gradle",
    "build.gradle.kts", ".github/workflows/gradle.yml",
}
PACKAGE = re.compile(r"(?m)^\s*package\s+([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)\s*(?:;|$)")
HUNK = re.compile(r"(?m)^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True)


def postimage_lines(diff):
    lines = set()
    for start, count in HUNK.findall(diff):
        first, length = int(start), int(count or 1)
        if length == 0:
            lines.update({max(first, 1), first + 1})
        else:
            lines.update(range(first, first + length))
    return lines


def classify(path):
    parts = PurePosixPath(path).parts
    if "src" not in parts or not path.endswith((".kt", ".java")):
        return None, None
    i = parts.index("src")
    if len(parts) < i + 4:
        return None, None
    module = "/".join(parts[:i])
    source_set = parts[i + 1]
    if "test" in source_set.lower():
        return None, None
    # Exact shared observation fixtures belong to commonTest/opt-in Android
    # or the separate browser verifier, never compileKotlinJvm output.
    # Do not claim PIT coverage for these source files.
    if path in {
        "examples/weather/debugTools/src/observationWire/kotlin/actron/example/weather/app/debug/"
        + name for name in (
            "OfflineObservationWire.kt", "OfflineWeatherObservationPipe.kt",
            "OfflineWeatherObservationView.kt", "OfflineWeatherViewerRouter.kt",
            "OfflineWeatherMessageSession.kt",
        )
    } or path == (
        "examples/weather/debugTools/src/browserWitness/kotlin/"
        "actron/example/weather/app/debug/ViewerControlProbe.kt"
    ):
        return module, "verification-only (test and opt-in debug fixture)"
    if module not in JVM_MODULES:
        return module, "outside JVM gate (no registered owning JVM test task)"
    if source_set in PLATFORM_SETS:
        return module, "platform-only"
    if source_set not in JVM_SOURCE_SETS or not path.endswith(".kt"):
        raise ValueError(f"Unclassified source set in a measured module: {path}")
    return module, "jvm"


def add_target(root, targets, path, lines):
    module, kind = classify(path)
    if kind != "jvm":
        raise ValueError(f"Not a registered JVM Kotlin source: {path}")
    file = root / path
    package = PACKAGE.search(file.read_text(encoding="utf-8"))
    if not package:
        raise ValueError(f"No JVM package in {path}")
    key = package.group(1), file.name
    for other in (root / module / "src").rglob(file.name):
        if other != file and classify(other.relative_to(root).as_posix())[1] == "jvm":
            match = PACKAGE.search(other.read_text(encoding="utf-8"))
            if match and match.group(1) == key[0]:
                raise ValueError(f"Ambiguous source identity: {path} and {other}")
    targets[module][key] = path, lines


def plan(root, base, head, pilot=False, pilot_on_change=False):
    targets, unmeasured = defaultdict(dict), []
    if base:
        fork = git(root, "merge-base", base, head).strip()
        changed = git(root, "diff", "--name-only", "-z", "--no-renames", fork, head)
        if pilot_on_change and PILOT_TRIGGER_PATHS.intersection(changed.split("\0")):
            pilot = True
        paths = git(root, "diff", "--name-only", "-z", "--no-renames", "--diff-filter=AMT", fork, head)
        for path in filter(None, paths.split("\0")):
            module, kind = classify(path)
            if kind == "jvm":
                lines = postimage_lines(git(root, "diff", "--no-ext-diff", "--no-color", "--unified=0", fork, head, "--", path))
                if not lines:
                    raise ValueError(f"No changed postimage lines in {path}")
                add_target(root, targets, path, lines)
            elif kind:
                unmeasured.append((path, kind))
    if pilot:
        add_target(root, targets, PILOT, None)
    return targets, unmeasured


def find_classes(class_dir, files):
    classes = defaultdict(list)
    for path in sorted(class_dir.rglob("*.class")):
        cls, source = identity(path)
        key = cls.rpartition(".")[0], source
        if key in files:
            classes[key].append(cls)
    for key in files.keys() - classes.keys():
        raise ValueError(f"No compiled JVM class matched {files[key][0]}")
    return sorted({cls for matches in classes.values() for cls in matches})


def review_report(report, files):
    root = ET.parse(report).getroot()
    mutants = root.findall("mutation")
    if root.tag != "mutations" or not mutants:
        raise ValueError("Expected a non-empty PIT report")
    seen = set()
    measured = set()
    counts = Counter()
    failures = []
    for mutant in mutants:
        key = mutant.findtext("mutatedClass", "").rpartition(".")[0], mutant.findtext("sourceFile", "")
        if key not in files:
            continue
        seen.add(key)
        path, lines = files[key]
        line = int(mutant.findtext("lineNumber", "0"))
        if lines is not None and line not in lines:
            continue
        parameters = mutant.findtext("methodDescription", "").partition(")")[0]
        if "Landroidx/compose/runtime/Composer;" in parameters:
            counts["COMPOSE_RENDERING_NOT_MEASURED"] += 1
            continue
        measured.add(key)
        status = mutant.get("status", "UNKNOWN")
        counts[status] += 1
        if status != "KILLED":
            failures.append(f"{path}:{line} {status} {mutant.findtext('description')}")
    for key in files.keys() - seen:
        failures.append(f"{files[key][0]}: no PIT mutations in compiled source; verify selection")
    for key in seen - measured:
        counts["FILES_WITH_ZERO_APPLICABLE_MUTANTS"] += 1
        print(f"{files[key][0]}: zero applicable mutants; no mutation coverage claimed", flush=True)
    return counts, failures


def run(root, targets):
    failures = []
    for module, files in sorted(targets.items()):
        module_dir = root / module
        report_dir = module_dir / "build/reports/pitest-diff"
        if report_dir.is_dir():
            shutil.rmtree(report_dir)
        task = JVM_MODULES[module]
        cli = ["./gradlew", "--console=plain", "--no-configuration-cache"]
        subprocess.run(cli + [f"{task}:compileKotlinJvm"], cwd=root, check=True)
        classes = find_classes(module_dir / "build/classes/kotlin/jvm/main", files)
        subprocess.run(cli + [f"{task}:pitestDiff",
                              f"-PactronMutationModule={task}",
                              "-PactronMutationClasses=" + ",".join(classes)], cwd=root, check=True)
        stats, problems = review_report(report_dir / "mutations.xml", files)
        print(f"{module}: {dict(stats)}; checked selected JVM scope", flush=True)
        failures.extend(problems)
    for problem in failures:
        print(problem, flush=True)
    return int(bool(failures))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--pilot", action="store_true")
    parser.add_argument("--pilot-on-change", action="store_true", help="Run the full pilot only when its code, test, or runner changed")
    parser.add_argument("--plan", action="store_true")
    args = parser.parse_args()
    if args.pilot_on_change and not args.base:
        parser.error("--pilot-on-change needs --base")
    if not args.base and not args.pilot:
        parser.error("provide --base or --pilot")
    root = Path(__file__).resolve().parents[1]
    try:
        if git(root, "rev-parse", args.head).strip() != git(root, "rev-parse", "HEAD").strip():
            raise ValueError("--head must be the checked-out revision")
        if not args.plan and git(root, "status", "--porcelain", "--untracked-files=no").strip():
            raise ValueError("Run on a checkout without tracked modifications")
        if not args.plan:
            untracked = git(root, "ls-files", "--others", "--exclude-standard", "-z")
            for path in filter(None, untracked.split("\0")):
                if path.endswith((".kt", ".java", ".gradle", ".gradle.kts", ".kts", ".toml")):
                    raise ValueError(f"Untracked input may change compiled code: {path}")
        targets, unmeasured = plan(root, args.base, args.head, args.pilot, args.pilot_on_change)
        for path, reason in unmeasured:
            print(f"Not measured by JVM PIT ({reason}): {path}", flush=True)
        for module, files in sorted(targets.items()):
            for path, lines in files.values():
                scope = "full file" if lines is None else f"{len(lines)} changed lines"
                print(f"{module}: {path}: {scope}", flush=True)
        if not targets:
            print("No JVM Kotlin sources selected.")
        return 0 if args.plan else run(root, targets)
    except (OSError, ValueError, KeyError, ET.ParseError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Mutation diff failed: {error}\n")


if __name__ == "__main__":
    raise SystemExit(main())
