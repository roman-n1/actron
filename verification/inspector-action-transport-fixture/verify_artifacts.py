"""Prove the standalone host uses one packaged runtime and reject real duplicates."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


MARKER = "actron/developer/action/CheckoutSourceWitness.class"
CORE_PREFIXES = ("actron/core/", "actron/statechart/")
ENTRY = "actron.developer.action.fixture.HostWitnessKt"
ACTION_ENTRY = "actron.developer.action.fixture.ActionHostWitnessKt"
ACTION_MARKERS = frozenset({"P2_ADMISSION_RECEIPTS:OK", "P2_REVOKE_CLOCK:OK", "P2_REVOKE_DECODER:OK",
                          "P2_OUTSTANDING_BOUND:OK", "P2_PRE_HANDOFF_CLOSE:OK", "P2_COMMITTED_CANCELLED:OK",
                          "P2_CANCEL_WAITER:OK", "P2_CLOSE_DURING_ACCEPTANCE:OK", "P2_CONCURRENT_REPLAY:OK",
                          "P2_REVOKE_HANDOFF:OK", "P2_ACCEPTANCE_PROBE_FAILURE:OK", "P2_INTERLEAVED_LOCAL:OK", "P2_STARTUP_PROBE_FAILURE:OK", "P2_FATAL_HANDOFF:OK", "P2_ATOMIC_LOCAL_WITNESS:14"})
OVERLAY_CLASS_BASES = tuple("actron/statechart/machine/" + name for name in (
    "MachineStore", "MachineStoreKt", "MachineStoreImpl", "MachineStoreDecisions", "MachineStoreQueue", "MachineStoreSubmission",
    "MachineStoreCompletion", "MachineStoreWork", "ReceiptCompletion",
))
ACTION_CLASS = "actron/statechart/machine/MachineStoreImpl.class"
ACTION_SOURCE = "actron/statechart/machine/MachineStore.kt"
SOURCE_FORBIDDEN = (b"actron.developer.action", b"bindDebugActions", b"offerWithReceipt", b"internal class ReceiptCompletion")
# Reuse the production physical scanner rather than a weaker class-name guess.
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "published-consumer"))
from release_boundary import verify_binary_boundary


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def classes(jar):
    require(jar.is_file() and jar.suffix == ".jar", f"Classpath is not a packaged JAR: {jar}")
    with zipfile.ZipFile(jar) as archive:
        names = [name for name in archive.namelist() if name.endswith(".class")]
    require(len(names) == len(set(names)), f"Duplicate class entry within JAR: {jar}")
    return set(names)


def runtime_classes(jar):
    return {name for name in classes(jar) if name.startswith(CORE_PREFIXES)}


def ordinary_marker_boundary(normal):
    require(not any(name.startswith("actron/developer/action/") for name in classes(normal)),
            "DEVELOPER_MARKER_IN_ORDINARY_ARTIFACT")


def marker_leak_control(runtime, normal):
    # Mutate only a disposable copy of the exact normal JAR; no Store or user data touched.
    with tempfile.TemporaryDirectory(prefix="actron-source-marker-leak-") as temporary:
        mutated = Path(temporary) / "ordinary-marker-leak.jar"
        shutil.copyfile(normal, mutated)
        with zipfile.ZipFile(runtime) as debug, zipfile.ZipFile(mutated, "a") as ordinary_copy:
            ordinary_copy.writestr(MARKER, debug.read(MARKER))
        try:
            ordinary_marker_boundary(mutated)
        except ValueError as error:
            require("DEVELOPER_MARKER_IN_ORDINARY_ARTIFACT" in str(error), f"Unexpected rejection: {error}")
        else:
            raise ValueError("Injected checkout-only marker was accepted")
    print("Injected actual checkout-only marker rejected")


def transport_leak_controls(runtime, normal):
    # Actual new protected action authority and existing single P0 TLS endpoint are forbidden
    # in an ordinary release even when moved under an innocent ZIP entry name.
    entries = (
        "actron/developer/action/ProtectedActionSession.class",
        "actron/developer/action/OwnerActionLedger.class",
        "actron/developer/inspector/ProtectedConsumerSession.class",
        "actron/developer/session/ProtectedReadStream.class",
    )
    ordinary = classes(normal)
    with tempfile.TemporaryDirectory(prefix="actron-transport-leak-") as directory:
        for index, name in enumerate(entries):
            require(name not in ordinary and name in classes(runtime), "Transport isolation failed")
            mutated = Path(directory) / "ordinary-transport-leak.jar"
            for member, expected in ((name, "Release binary boundary violated"),
                                     (f"innocent/Library{index}.class", "Binary class identity differs from archive path")):
                shutil.copyfile(normal, mutated)
                with zipfile.ZipFile(runtime) as debug, zipfile.ZipFile(mutated, "a") as copy:
                    copy.writestr(member, debug.read(name))
                try:
                    verify_binary_boundary([("normal", mutated)], [])
                except ValueError as error:
                    require(expected in str(error), f"Unexpected denial: {error}")
                else:
                    raise ValueError(f"Actual protected transport class entered ordinary release: {name}")
                print(f"Injected actual transport class rejected: {member}")


def verify_runtime(runtime, classpath):
    owners = [jar for jar in classpath if runtime_classes(jar)]
    require(owners == [runtime], f"DUPLICATE_RUNTIME_ARTIFACT:{owners}")


def run_host(java, host, runtime, classpath, duplicate=False):
    process = subprocess.run([java, "-cp", os.pathsep.join(map(str, [host, *classpath])), ENTRY, str(runtime)],
                             text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30)
    if duplicate:
        require(process.returncode != 0 and "DUPLICATE_RUNTIME:" in process.stdout and "CHECKOUT_RUNTIME_ONLY:" not in process.stdout,
                f"Duplicate normal JAR did not fail before the local dispatch:\n{process.stdout}")
    else:
        require(process.returncode == 0 and "CHECKOUT_RUNTIME_ONLY:1" in process.stdout,
                f"Actual packaged host failed:\n{process.stdout}")
    print(process.stdout.strip())


def seam_class_boundary(ordinary):
    # The binary oracle is independently pinned from the verified exact ordinary build.
    # A renamed or same-name injected class need not contain any developer marker.
    pins = json.loads((Path(__file__).resolve().parent / "fixtures/overlays/ordinary-seam-class-pins.json").read_text())
    actual = {name for name in classes(ordinary)
              if any(name == base + ".class" or name.startswith(base + "$") for base in OVERLAY_CLASS_BASES)}
    require(actual == pins.keys(), "ORDINARY_SEAM_CLASS_MISMATCH: inventory")
    with zipfile.ZipFile(ordinary) as archive:
        for name, expected in pins.items():
            require(hashlib.sha256(archive.read(name)).hexdigest() == expected,
                    f"ORDINARY_SEAM_CLASS_MISMATCH:{name}")


def same_name_seam_leak_controls(runtime, normal):
    with tempfile.TemporaryDirectory(prefix="actron-seam-class-leak-") as temporary:
        mutated = Path(temporary) / "ordinary-same-name-seam.jar"
        with zipfile.ZipFile(runtime) as debug, zipfile.ZipFile(normal) as baseline:
            names = (name for name in baseline.namelist() if name in debug.namelist()
                     and any(name == base + ".class" or name.startswith(base + "$") for base in OVERLAY_CLASS_BASES)
                     and name.endswith(".class") and debug.read(name) != baseline.read(name))
            differences = list(names)
            for required in ("MachineStoreDecisions", "MachineStoreSubmission", "MachineStoreImpl"):
                require("actron/statechart/machine/" + required + ".class" in differences,
                        f"Expected real changed seam class: {required}")
            for name in differences:
                replace_member(normal, mutated, name, debug.read(name))
                try:
                    seam_class_boundary(mutated)
                except ValueError as error:
                    require("ORDINARY_SEAM_CLASS_MISMATCH:" + name in str(error), f"Unexpected denial: {error}")
                else:
                    raise ValueError(f"Actual same-name injected seam class accepted: {name}")
                print(f"Injected actual same-name seam class rejected: {name}")


def action_runtime_inventory(runtime, normal):
    debug, ordinary = runtime_classes(runtime), runtime_classes(normal)
    changed = debug ^ ordinary
    def allowed(name):
        return any(name == base + ".class" or name.startswith(base + "$") for base in OVERLAY_CLASS_BASES)
    require(changed and all(allowed(name) for name in changed),
            f"Unexpected overlay class inventory change: {sorted(name for name in changed if not allowed(name))}")
    for marker in ("actron/developer/action/DebugActionAuthority.class",
                   "actron/developer/action/DebugActionBinding.class",
                   "actron/developer/action/MachineReceiptTicket.class",
                   "actron/statechart/machine/ReceiptCompletion.class", ACTION_CLASS):
        require(marker in classes(runtime) and (marker == ACTION_CLASS or marker not in classes(normal)),
                f"Incorrect action marker: {marker}")
    verify_binary_boundary([("normal", normal)], [])


def replace_member(original, destination, member, payload):
    with zipfile.ZipFile(original) as before, zipfile.ZipFile(destination, "w") as after:
        names = before.namelist()
        require(names.count(member) == 1, f"Expected exact archive member: {member}")
        for entry in before.infolist():
            after.writestr(entry, payload if entry.filename == member else before.read(entry))


def action_class_leak_control(runtime, normal):
    with tempfile.TemporaryDirectory(prefix="actron-action-class-leak-") as temporary:
        mutated = Path(temporary) / "ordinary-actual-overlay.jar"
        with zipfile.ZipFile(runtime) as debug, zipfile.ZipFile(normal) as baseline:
            actual = debug.read(ACTION_CLASS)
            require(actual != baseline.read(ACTION_CLASS), "Overlay class was not actually changed")
        replace_member(normal, mutated, ACTION_CLASS, actual)
        try:
            verify_binary_boundary([("normal", mutated)], [])
        except ValueError as error:
            require("Release binary boundary violated" in str(error), f"Unexpected denial: {error}")
        else:
            raise ValueError("Actual modified core overlay class escaped release scan")
    print("Injected actual same-name MachineStoreImpl overlay rejected")


def source_boundary(path):
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), "Duplicate source archive member")
        matches = [name for name in names if name.endswith(ACTION_SOURCE)]
        require(len(matches) == 1, "Expected one ordinary MachineStore source")
        for entry in archive.infolist():
            if entry.filename.endswith(".kt"):
                require("actron/developer/action/" not in entry.filename and not entry.filename.endswith("ReceiptCompletion.kt"),
                        "DEVELOPER_SOURCE_LEAK")
                payload = archive.read(entry)
                require(not any(marker in payload for marker in SOURCE_FORBIDDEN), "DEVELOPER_SOURCE_LEAK")
        pins = json.loads((Path(__file__).resolve().parent / "fixtures/overlays/manifest.json").read_text())
        for name, pin in pins.items():
            same = [member for member in names if member.endswith("actron/statechart/machine/" + name)]
            require(len(same) == 1 and hashlib.sha256(archive.read(same[0])).hexdigest() == pin["original"],
                    "DEVELOPER_SOURCE_LEAK: ordinary seam source bytes differ")
        return matches[0]


def action_source_leak_control(normal_sources):
    member = source_boundary(normal_sources)
    overlay = Path(__file__).resolve().parent / "fixtures/overlays/MachineStore.kt"
    with tempfile.TemporaryDirectory(prefix="actron-action-source-leak-") as temporary:
        mutated = Path(temporary) / "ordinary-actual-overlay-sources.jar"
        replace_member(normal_sources, mutated, member, overlay.read_bytes())
        try:
            source_boundary(mutated)
        except ValueError as error:
            require("DEVELOPER_SOURCE_LEAK" in str(error), f"Unexpected source denial: {error}")
        else:
            raise ValueError("Actual modified ordinary-path Kotlin source escaped release scan")
    print("Injected actual same-name MachineStore source rejected")


def run_action_host(java, host, runtime, classpath, duplicate=False):
    process = subprocess.run([java, "-cp", os.pathsep.join(map(str, [host, *classpath])), ACTION_ENTRY, str(runtime)],
                             text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90)
    lines = set(process.stdout.splitlines())
    if duplicate:
        require(process.returncode != 0 and "DUPLICATE_RUNTIME:" in process.stdout and not ACTION_MARKERS.intersection(lines),
                f"Duplicate action runtime reached action witness:\n{process.stdout}")
        print("Duplicate runtime rejected by actual action host before dispatch")
    else:
        require(process.returncode == 0 and ACTION_MARKERS <= lines,
                f"Actual atomic action witness failed:\n{process.stdout}")
        print(process.stdout.strip())


def verify(runtime, normal, host, java, classpath, actions=False, normal_sources=None):
    runtime, normal, host = (path.resolve(strict=True) for path in (runtime, normal, host))
    classpath = [path.resolve(strict=True) for path in classpath]
    normal_before = sha256(normal)
    require(runtime != normal and runtime in classpath and normal not in classpath, "Incorrect runtime selection")
    require(len(classpath) == len(set(classpath)), "Repeated classpath artifact")
    require(MARKER in classes(runtime), "Checkout-only marker missing")
    ordinary_marker_boundary(normal)
    marker_leak_control(runtime, normal)
    if actions:
        require(normal_sources is not None, "Action isolation requires ordinary Kotlin source archive")
        normal_sources = normal_sources.resolve(strict=True)
        sources_before = sha256(normal_sources)
        action_runtime_inventory(runtime, normal)
        seam_class_boundary(normal)
        same_name_seam_leak_controls(runtime, normal)
        transport_leak_controls(runtime, normal)
        action_class_leak_control(runtime, normal)
        action_source_leak_control(normal_sources)
    else:
        require(runtime_classes(runtime) == runtime_classes(normal), "Checkout runtime class inventory differs from ordinary source")
    verify_runtime(runtime, [host, *classpath])
    run_host(java, host, runtime, classpath)
    if actions:
        run_action_host(java, host, runtime, classpath)
        run_action_host(java, host, runtime, [*classpath, normal], duplicate=True)
        require(sha256(normal_sources) == sources_before, "Ordinary sources archive changed")
    try:
        verify_runtime(runtime, [host, *classpath, normal])
    except ValueError as error:
        require("DUPLICATE_RUNTIME_ARTIFACT:" in str(error), f"Unexpected rejection: {error}")
    else:
        raise ValueError("Duplicate ordinary runtime JAR was accepted")
    run_host(java, host, runtime, [*classpath, normal], duplicate=True)
    require(sha256(normal) == normal_before, "Ordinary runtime artifact changed")
    print(f"Ordinary JAR unchanged: {normal_before}; debug marker excluded; exact one runtime verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("runtime", "normal", "host"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--actions", action="store_true")
    parser.add_argument("--normal-sources", type=Path)
    parser.add_argument("--classpath", nargs="+", type=Path, required=True)
    args = parser.parse_args()
    verify(args.runtime, args.normal, args.host, args.java, args.classpath, args.actions, args.normal_sources)


if __name__ == "__main__":
    main()
