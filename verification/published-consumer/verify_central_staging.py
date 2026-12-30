"""Check the exact local Maven repositories that the pinned Central plugin uploads.

No network, secrets or publishing APIs: the calling build must run this as its
last task, after the publication tasks and before the plugin's end-of-build upload.
"""
import argparse
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from platforms import RELEASE_TARGETS, release_coordinates
from publication_metadata import (documentation_payload, load_module_metadata, require,
                                  verify_bom, verify_documentation_archives)

if not __debug__:
    raise SystemExit("Central staging verification requires Python assertions enabled")
CHECKSUMS = {".md5", ".sha1", ".sha256", ".sha512"}


def collect_repositories(repositories, destination, group, version):
    group_path = Path(*group.split("."))
    for repository in repositories:
        require(repository.is_dir() and not repository.is_symlink(), f"Missing or linked staging repository: {repository}")
        found = False
        for source in sorted(repository.rglob("*")):
            require(not source.is_symlink(), f"Linked staging entry: {source}")
            if source.is_dir():
                continue
            require(source.is_file(), f"Unexpected staging entry: {source}")
            relative = source.relative_to(repository)
            # This matches the Central plugin's omission of Maven index metadata.
            if "maven-metadata" in source.name:
                continue
            try:
                tail = relative.relative_to(group_path).parts
            except ValueError as exc:
                raise ValueError(f"Unexpected group in staging: {relative}") from exc
            require(len(tail) == 3 and tail[1] == version, f"Unexpected staging coordinate: {relative}")
            require(tail[2].startswith(f"{tail[0]}-{version}.") or tail[2].startswith(f"{tail[0]}-{version}-"),
                    f"Unexpected staging filename: {relative}")
            target = destination / relative
            require(not target.exists(), f"Duplicate upload path: {relative}")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)
            found = True
        require(found, f"Empty staging repository: {repository}")


def validate_inventory(repo, group, version, covered_coordinates):
    base = repo / Path(*group.split("."))
    expected = verify_bom(base / "actron-bom" / version, group, version, covered_coordinates)
    actual = {entry.name for entry in base.iterdir()}
    require(actual == expected, f"Staged BOM inventory mismatch: missing {expected - actual}, extra {actual - expected}")
    for artifact in sorted(expected):
        folder = base / artifact / version
        stem = f"{artifact}-{version}"
        require((folder / f"{stem}.pom").is_file(), f"Missing POM: {artifact}")
        metadata = folder / f"{stem}.module"
        require(metadata.is_file(), f"Missing Gradle metadata: {artifact}")
        refs = set()
        for variant in load_module_metadata(metadata)["variants"]:
            for item in variant.get("files", []):
                documentation_payload(variant, item, stem)
                refs.add(item["url"])
        allowed = refs | {f"{stem}.pom", f"{stem}.module"}
        if artifact != "actron-bom":
            verify_documentation_archives(folder, stem)
            allowed |= {f"{stem}-sources.jar", f"{stem}-javadoc.jar", f"{stem}-kotlin-tooling-metadata.json"}
        # Only the Gradle metadata may declare runtime artifacts. Sidecars must
        # name an actual allowed artifact (or its signature).
        for path in folder.iterdir():
            name = path.name
            if path.suffix in CHECKSUMS:
                name = Path(name).stem
                require((folder / name).is_file(), f"Orphan staging checksum: {artifact}/{path.name}")
            if name.endswith(".asc"):
                name = name[:-4]
                require((folder / name).is_file(), f"Orphan staging signature: {artifact}/{path.name}")
            require(name in allowed, f"Unreferenced staging file: {artifact}/{path.name}")
    return len(expected)


def verify(repositories, group, version):
    with tempfile.TemporaryDirectory(prefix="actron-central-stage-") as temporary:
        repo = Path(temporary)
        collect_repositories(repositories, repo, group, version)
        count = validate_inventory(repo, group, version, release_coordinates())
        scanner = Path(__file__).with_name("verify_metadata.py")
        for target in RELEASE_TARGETS:
            subprocess.run([sys.executable, str(scanner), str(repo), group, version, target], check=True)
        print(f"Verified exact pre-upload Central staging: {count} coordinates, {len(RELEASE_TARGETS)} profiles")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("group")
    parser.add_argument("version")
    parser.add_argument("repositories", nargs="+", type=Path)
    args = parser.parse_args()
    verify(args.repositories, args.group, args.version)


if __name__ == "__main__":
    main()
