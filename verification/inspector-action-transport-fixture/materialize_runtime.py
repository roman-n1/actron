"""Compose a private standalone JVM snapshot from exact committed runtime bytes.

Opt-in action mode permits only the five fixed, pinned, reviewed replacements and explicit
fixture sources. It never writes a checkout source tree or accepts caller-supplied patches.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import tempfile


FIXTURE = Path(__file__).resolve().parent
CHECKOUT = FIXTURE.parent.parent
SOURCE_PREFIXES = (
    "actron-statechart/src/commonMain/kotlin",
    "actron-statechart/src/jvmAndroidMain/kotlin",
)
STRICT = ".actron/nullability/strict"
BASELINE = ".actron/nullability/baseline.tsv"
MANIFEST = "source-manifest.json"
MARKER = "fixture-runtime/src/jvmMain/kotlin/actron/developer/action/CheckoutSourceWitness.kt"
HOST = "fixture-host/src/main/kotlin/actron/developer/action/fixture/HostWitness.kt"
NEGATIVE = "fixture-runtime/src/jvmMain/kotlin/actron/developer/action/NullableNegative.kt"
FIXTURE_INPUTS = {
    MARKER: "fixtures/src/jvmMain/kotlin/actron/developer/action/CheckoutSourceWitness.kt",
    HOST: "fixtures/src/main/kotlin/actron/developer/action/fixture/HostWitness.kt",
}
OVERLAY_NAMES = frozenset({"MachineStore.kt", "MachineStoreDecisions.kt", "MachineStoreQueue.kt",
                           "MachineStoreSubmission.kt", "MachineStoreWork.kt"})
OVERLAY_PREFIX = SOURCE_PREFIXES[0] + "/actron/statechart/machine/"
OVERLAY_MANIFEST = "fixtures/overlays/manifest.json"
ACTION_INPUTS = {
    "fixture-runtime/src/jvmMain/kotlin/actron/developer/action/ProtectedActionSession.kt": "fixtures/src/jvmMain/kotlin/actron/developer/action/ProtectedActionSession.kt",
    "fixture-runtime/src/jvmMain/kotlin/actron/developer/action/TransportActionWitness.kt": "fixtures/src/jvmMain/kotlin/actron/developer/action/TransportActionWitness.kt",
    "fixture-host/src/main/kotlin/actron/developer/action/fixture/TransportHost.kt": "fixtures/src/main/kotlin/actron/developer/action/fixture/TransportHost.kt",

    "fixture-runtime/src/commonMain/kotlin/actron/developer/action/ActionReceipt.kt": "fixtures/src/commonMain/kotlin/actron/developer/action/ActionReceipt.kt",
    "fixture-runtime/src/commonMain/kotlin/actron/developer/action/DebugActionAuthority.kt": "fixtures/src/commonMain/kotlin/actron/developer/action/DebugActionAuthority.kt",
    "fixture-runtime/src/commonMain/kotlin/actron/developer/action/DebugActionBinding.kt": "fixtures/src/commonMain/kotlin/actron/developer/action/DebugActionBinding.kt",
    "fixture-runtime/src/commonMain/kotlin/actron/statechart/machine/ReceiptCompletion.kt": "fixtures/src/commonMain/kotlin/actron/statechart/machine/ReceiptCompletion.kt",
    "fixture-runtime/src/jvmMain/kotlin/actron/developer/action/AtomicActionWitness.kt": "fixtures/src/jvmMain/kotlin/actron/developer/action/AtomicActionWitness.kt",
    "fixture-host/src/main/kotlin/actron/developer/action/fixture/ActionHostWitness.kt": "fixtures/src/main/kotlin/actron/developer/action/fixture/ActionHostWitness.kt",
}
P0_NAMES = frozenset(['InspectorMetadataAttachment.kt', 'MetadataGroupReadSession.kt', 'MetadataGroupWire.kt', 'OwnerApprovedMetadataGroup.kt', 'ProtectedConsumerSession.kt', 'ProtectedMetadataGroupReadStream.kt', 'ProtectedReadStream.kt', 'ReadOnlyMessageSession.kt', 'ReadSessionControl.kt', 'SelectedReadIdentity.kt', 'StructuralInspectorRegistry.kt'])
P0_OVERLAYS = frozenset(['InspectorMetadataAttachment.kt', 'MetadataGroupReadSession.kt', 'OwnerApprovedMetadataGroup.kt', 'ProtectedConsumerSession.kt', 'ProtectedMetadataGroupReadStream.kt', 'ProtectedReadStream.kt'])
SKIPPED = {"build", ".gradle", "node_modules"}
MAX_FILE = 2 * 1024 * 1024
MAX_TOTAL = 32 * 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def git(*args):
    return subprocess.check_output(["git", "-C", str(CHECKOUT), *args])


def digest(data):
    return hashlib.sha256(data).hexdigest()


def relative_path(value):
    path = PurePosixPath(value)
    require(not path.is_absolute() and str(path) == value, f"Non-canonical path: {value}")
    require(path.parts and all(part not in {".", ".."} and re.fullmatch(r"[A-Za-z0-9._-]+", part) for part in path.parts),
            f"Invalid path: {value}")
    return path


def validate_revision(revision):
    require(re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", revision), "Use an exact full commit SHA")
    require(git("rev-parse", "--verify", revision + "^{commit}").decode().strip() == revision,
            "Source revision must be the exact commit object")


def private_root(path):
    root = Path(path)
    require(root.is_absolute() and root.is_dir() and not root.is_symlink() and root.resolve() == root,
            "Source snapshot root must be a canonical private directory")
    require(root != CHECKOUT and CHECKOUT not in root.parents,
            "Generated source snapshot must be outside the checkout")
    require(not SKIPPED.intersection(root.parts), "Nullability compiler excludes this path")
    require(root.stat().st_uid == os.getuid() and stat.S_IMODE(root.stat().st_mode) & 0o077 == 0,
            "Source snapshot root must be owner-only")
    return root


def checked_blobs(entries):
    require(sum(size for _, size in entries) <= MAX_TOTAL, "Source snapshot is too large")
    for oid, size in entries:
        require(re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", oid), "Invalid source blob identity")
        require(0 <= size <= MAX_FILE, f"Invalid source blob size {size}")
    # The committed tree supplies lengths before reading; one bounded batch avoids hundreds of Git subprocesses.
    raw = subprocess.check_output(["git", "-C", str(CHECKOUT), "cat-file", "--batch"],
                                  input="".join(oid + "\n" for oid, _ in entries).encode("ascii"))
    contents, offset = [], 0
    for oid, size in entries:
        header_end = raw.find(b"\n", offset)
        require(header_end >= offset and raw[offset:header_end] == f"{oid} blob {size}".encode("ascii"),
                "Unexpected exact blob response")
        start = header_end + 1
        end = start + size
        require(end < len(raw) and raw[end:end + 1] == b"\n", "Truncated exact blob response")
        contents.append(raw[start:end])
        offset = end + 1
    require(offset == len(raw), "Unexpected extra blob data")
    return contents


def fixture_bytes(source):
    relative_path(source)
    path = FIXTURE / source
    require(path.is_file() and not path.is_symlink() and path.resolve() == path,
            f"Fixture source must be a regular, unlinked file: {source}")
    require(0 < path.stat().st_size <= MAX_FILE, f"Invalid fixture source size: {source}")
    return path.read_bytes()


def verified_overlays():
    pins = json.loads(fixture_bytes(OVERLAY_MANIFEST))
    require(isinstance(pins, dict) and set(pins) == OVERLAY_NAMES, "Unexpected overlay path inventory")
    replacements = {}
    for name in sorted(OVERLAY_NAMES):
        pin = pins[name]
        require(isinstance(pin, dict) and set(pin) == {"original", "replacement"}
                and all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) for value in pin.values()),
                f"Invalid overlay pin: {name}")
        source = "fixtures/overlays/" + name
        data = fixture_bytes(source)
        require(digest(data) == pin["replacement"], f"Replacement source digest differs: {name}")
        replacements[OVERLAY_PREFIX + name] = (pin["original"], source, data)
    return replacements


def expected_snapshot(revision, negative=False, actions=False):
    validate_revision(revision)
    records, contents = [], {}

    def add(destination, source, origin, data, blob=""):
        relative_path(destination)
        require(destination not in contents, f"Duplicate output: {destination}")
        contents[destination] = data
        records.append(dict(path=destination, source=source, origin=origin, blob=blob,
                            sha256=digest(data), bytes=len(data)))

    tree = git("ls-tree", "--full-tree", "-r", "-l", "-z", revision, "--", *SOURCE_PREFIXES, STRICT, BASELINE)
    sources = []
    for item in tree.split(b"\0"):
        if not item:
            continue
        header, raw = item.split(b"\t", 1)
        mode, kind, oid, size = header.decode("ascii").split()
        source = raw.decode("utf-8")
        relative_path(source)
        require(mode == "100644" and kind == "blob", f"Not a regular source blob: {source}")
        require(source in {STRICT, BASELINE} or (source.endswith(".kt") and any(source.startswith(prefix + "/") for prefix in SOURCE_PREFIXES)),
                f"Unexpected source input: {source}")
        require(source == BASELINE or int(size) > 0, f"Empty source blob: {source}")
        sources.append((source, oid, int(size)))
    require(1 < len(sources) <= 300 and len({source for source, _, _ in sources}) == len(sources),
            "Unexpected or duplicate runtime source inventory")
    overlays = verified_overlays() if actions else {}
    for (source, oid, _), data in zip(sources, checked_blobs([(oid, size) for _, oid, size in sources]), strict=True):
        if source in overlays:
            original, replacement_source, replacement = overlays.pop(source)
            require(digest(data) == original, f"Original overlay source drift: {source}")
            add(source, replacement_source, "overlay", replacement, oid)
        else:
            add(source, source, "git", data, oid)
    require(not overlays, "Missing exact original overlay source")

    require(STRICT in contents and contents[STRICT].strip(), "Strict policy marker is missing")
    require(BASELINE in contents and not contents[BASELINE], "Strict source snapshot requires the exact empty reviewed baseline")
    require(all(any(path.startswith(prefix + "/") for path in contents) for prefix in SOURCE_PREFIXES),
            "A runtime source set is missing")
    fixture_inputs = dict(FIXTURE_INPUTS)
    if actions:
        fixture_inputs.update(ACTION_INPUTS)
    if negative:
        fixture_inputs[NEGATIVE] = "fixtures/NullableNegative.kt.txt"
    for destination, source in fixture_inputs.items():
        add(destination, source, "fixture", fixture_bytes(source))
    if actions:
        pins = json.loads(fixture_bytes("fixtures/p0-overlays/manifest.json"))
        require(set(pins) == P0_NAMES, "Unexpected P0 overlay inventory")
        for name, pin in sorted(pins.items()):
            source, destination = pin["source"], pin["destination"]
            require(source.startswith("verification/inspector-read-session/src/") and source.endswith("/" + name), "Unexpected P0 source")
            require(destination.startswith("fixture-runtime/src/jvmMain/kotlin/actron/developer/") and destination.endswith("/" + name), "Unexpected P0 output")
            data = git("show", revision + ":" + source)
            require(digest(data) == pin["original"], "Original P0 source drift: " + name)
            if "overlay" in pin:
                require(name in P0_OVERLAYS and pin["overlay"] == "fixtures/p0-overlays/" + name, "Unexpected P0 replacement")
                replacement = fixture_bytes(pin["overlay"])
                require(digest(replacement) == pin["replacement"], "P0 replacement digest differs: " + name)
                add(destination, pin["overlay"], "p0-overlay", replacement)
            else:
                require(name not in P0_OVERLAYS, "Missing P0 overlay")
                add(destination, source, "p0-git", data)
    require(sum(len(data) for data in contents.values()) <= MAX_TOTAL, "Source snapshot is too large")
    manifest = dict(revision=revision, negative=negative, actions=actions, core_trees={prefix: git("rev-parse", f"{revision}:{prefix}").decode().strip() for prefix in SOURCE_PREFIXES},
                    entries=sorted(records, key=lambda record: record["path"]))
    return manifest, contents


def materialize(revision, negative=False, actions=False):
    manifest, contents = expected_snapshot(revision, negative, actions)
    root = private_root(Path(tempfile.mkdtemp(prefix="actron-checkout-runtime-")).resolve())
    for location, data in contents.items():
        destination = root / relative_path(location)
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        destination.chmod(0o400)
    (root / MANIFEST).write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    (root / MANIFEST).chmod(0o400)
    verify(root, revision, negative, actions)
    return root


def verify(path, revision, negative=False, actions=False):
    root = private_root(path)
    manifest, contents = expected_snapshot(revision, negative, actions)
    actual = set()
    for item in root.rglob("*"):
        location = item.relative_to(root).as_posix()
        relative_path(location)
        require(not item.is_symlink() and item.resolve() == item, f"Linked source snapshot entry: {location}")
        if item.is_dir():
            continue
        require(item.is_file(), f"Unexpected source snapshot entry: {location}")
        actual.add(location)
    require(actual == set(contents) | {MANIFEST}, f"Source snapshot inventory differs: {sorted(actual ^ (set(contents) | {MANIFEST}))}")
    manifest_path = root / MANIFEST
    require(manifest_path.stat().st_size <= MAX_FILE, "Oversized manifest")
    require(json.loads(manifest_path.read_text(encoding="utf-8")) == manifest, "Source manifest differs from exact inputs")
    for location, expected in contents.items():
        item = root / relative_path(location)
        require(item.stat().st_size == len(expected) and item.read_bytes() == expected,
                f"Source bytes differ: {location}")
    return len(contents)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--negative", action="store_true")
    parser.add_argument("--actions", action="store_true")
    parser.add_argument("--verify", type=Path)
    arguments = parser.parse_args()
    if arguments.verify is not None:
        count = verify(arguments.verify, arguments.revision, arguments.negative, arguments.actions)
        print(f"Verified exact runtime source snapshot: {count} files")
    else:
        print(materialize(arguments.revision, arguments.negative, arguments.actions))


if __name__ == "__main__":
    main()
