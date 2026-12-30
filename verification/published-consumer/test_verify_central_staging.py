import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from platforms import RELEASE_TARGETS, release_coordinates, release_profile
from test_release_boundary import archive, class_bytes
from verify_central_staging import collect_repositories, validate_inventory

GROUP = "io.example"
VERSION = "1.0.0"
COVERED = {"actron-bom", "actron-statechart"}


def coordinate(repo, artifact):
    folder = repo / "io/example" / artifact / VERSION
    folder.mkdir(parents=True, exist_ok=True)
    stem = f"{artifact}-{VERSION}"
    (folder / f"{stem}.pom").write_text(f"""<project xmlns='http://maven.apache.org/POM/4.0.0'>
      <groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId><version>{VERSION}</version>
      <name>Actron</name><packaging>{"pom" if artifact == "actron-bom" else "jar"}</packaging>
      </project>""")
    (folder / f"{stem}.module").write_text(json.dumps({
        "component": {"group": GROUP, "module": artifact, "version": VERSION}, "variants": []
    }))
    return folder, stem


def bom(repo, covered):
    folder, stem = coordinate(repo, "actron-bom")
    artifacts = sorted(covered - {"actron-bom"})
    constraints = [
        {"group": GROUP, "module": artifact, "version": {"requires": VERSION}}
        for artifact in artifacts
    ]
    managed = "".join(
        f"<dependency><groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId>"
        f"<version>{VERSION}</version></dependency>"
        for artifact in artifacts
    )
    (folder / f"{stem}.pom").write_text(f"""<project xmlns='http://maven.apache.org/POM/4.0.0'>
      <groupId>{GROUP}</groupId><artifactId>actron-bom</artifactId><version>{VERSION}</version>
      <packaging>pom</packaging>
      <dependencyManagement><dependencies>{managed}</dependencies></dependencyManagement></project>""")
    metadata = {
        "component": {"group": GROUP, "module": "actron-bom", "version": VERSION},
        "variants": [
            {"name": name, "attributes": {"org.gradle.category": "platform", "org.gradle.usage": usage},
             "dependencyConstraints": constraints}
            for name, usage in (("apiElements", "java-api"), ("runtimeElements", "java-runtime"))
        ],
    }
    (folder / f"{stem}.module").write_text(json.dumps(metadata))
    return folder / f"{stem}.module"


def variant_payload(folder, filename, content, category="library", docstype=None):
    (folder / filename).write_bytes(content)
    attributes = {"org.gradle.category": category}
    if docstype is not None:
        attributes["org.gradle.docstype"] = docstype
    return {"name": "variant", "attributes": attributes, "files": [
        {"name": filename, "url": filename, "size": len(content),
         "sha256": hashlib.sha256(content).hexdigest()}
    ]}


def mutate_metadata(path, mutation):
    metadata = json.loads(path.read_text())
    mutation(metadata)
    path.write_text(json.dumps(metadata))


class CentralStagingTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.bom, self.core, self.output = (self.root / item for item in ("bom", "core", "combined"))
        self.bom_metadata = bom(self.bom, COVERED)
        self.folder, self.stem = coordinate(self.core, "actron-statechart")
        self.output.mkdir()

    def collect(self):
        collect_repositories([self.bom, self.core], self.output, GROUP, VERSION)

    def test_exact_split_repositories_and_normal_sidecars(self):
        variant = variant_payload(self.folder, f"{self.stem}.jar", b"runtime")
        mutate_metadata(self.folder / f"{self.stem}.module", lambda metadata: metadata["variants"].append(variant))
        (self.folder / f"{self.stem}.jar.asc").write_bytes(b"signature")
        (self.folder / f"{self.stem}.jar.asc.sha1").write_bytes(b"checksum")
        (self.folder.parent / "maven-metadata.xml").write_bytes(b"excluded")
        self.collect()
        self.assertEqual(validate_inventory(self.output, GROUP, VERSION, COVERED), 2)
        self.assertEqual((self.output / "io/example/actron-statechart" / VERSION / f"{self.stem}.jar").read_bytes(), b"runtime")

    def test_duplicate_upload_path_even_identical_bytes_is_rejected(self):
        coordinate(self.bom, "actron-statechart")
        with self.assertRaisesRegex(ValueError, "Duplicate upload path"):
            self.collect()

    def test_unmanaged_coordinate_is_rejected(self):
        coordinate(self.core, "actron-unexpected")
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM inventory mismatch"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_bom_with_unchecked_coordinate_is_rejected(self):
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM binary-check coverage mismatch"):
            validate_inventory(self.output, GROUP, VERSION, {"actron-bom"})

    def test_unreferenced_binary_is_rejected(self):
        (self.folder / f"{self.stem}-remote.jar").write_bytes(b"hidden")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Unreferenced staging file"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_orphan_signature_is_rejected(self):
        (self.folder / f"{self.stem}-sources.jar.asc").write_bytes(b"orphan")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Orphan staging signature"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_wrong_version_and_linked_file_are_rejected(self):
        other = self.core / "io/example/actron-statechart/9.9.9"
        other.mkdir()
        unexpected = other / "actron-statechart-9.9.9.pom"
        unexpected.write_bytes(b"unexpected")
        with self.assertRaisesRegex(ValueError, "Unexpected staging coordinate"):
            self.collect()
        unexpected.unlink()
        link = self.folder / f"{self.stem}.jar"
        link.symlink_to(self.folder / f"{self.stem}.pom")
        # New destination avoids obscuring the symlink error with previous copies.
        self.output = self.root / "second"
        self.output.mkdir()
        with self.assertRaisesRegex(ValueError, "Linked staging entry"):
            self.collect()


    def declare(self, classifier, content, category="library", docstype=None):
        variant = variant_payload(self.folder, f"{self.stem}{classifier}", content, category, docstype)
        mutate_metadata(self.folder / f"{self.stem}.module", lambda metadata: metadata["variants"].append(variant))

    def test_true_documentation_classifiers_are_allowed(self):
        self.declare("-sources.jar", archive({"Store.kt": b"class Store"}), "documentation", "sources")
        (self.folder / f"{self.stem}-javadoc.jar").write_bytes(archive({"META-INF/MANIFEST.MF": b""}))
        self.collect()
        self.assertEqual(validate_inventory(self.output, GROUP, VERSION, COVERED), 2)

    def test_runtime_cannot_hide_behind_sources_classifier_even_with_valid_hash(self):
        self.declare("-sources.jar", archive({
            "actron/developer/Server.class": class_bytes("actron/developer/Server")
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "Documentation classifier"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_documentation_category_cannot_hide_runtime_filename(self):
        self.declare(".jar", archive({"Store.kt": b"class Store"}), "documentation", "sources")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Documentation classifier"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_docstype_must_match_classifier(self):
        self.declare("-sources.jar", archive({"Store.kt": b"class Store"}), "documentation", "javadoc")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Documentation classifier"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_true_documentation_cannot_carry_class_bytes(self):
        self.declare("-sources.jar", archive({
            "actron/developer/Server.class": class_bytes("actron/developer/Server")
        }), "documentation", "sources")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Binary in documentation"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_unreferenced_javadoc_cannot_carry_nested_runtime_archive(self):
        (self.folder / f"{self.stem}-javadoc.jar").write_bytes(archive({
            "extra.jar": archive({"actron/developer/Server.class": class_bytes("actron/developer/Server")})
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "Binary in documentation"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_cannot_pull_runtime_dependency(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1].update({
            "dependencies": [{"group": GROUP, "module": "actron-statechart", "version": {"requires": VERSION}}]
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "constraint-only"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_cannot_redirect_runtime_variant(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1].update({
            "available-at": {"group": GROUP, "module": "actron-statechart", "version": VERSION, "url": "../../other.module"}
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "constraint-only"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_cannot_declare_runtime_payload(self):
        variant = variant_payload(self.bom_metadata.parent, f"actron-bom-{VERSION}.jar", b"runtime")
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1].update({"files": variant["files"]}))
        self.collect()
        with self.assertRaisesRegex(ValueError, "constraint-only"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_constraint_cannot_be_missing_or_divergent(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1].update({"dependencyConstraints": []}))
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM constraint inventory"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_constraint_must_use_exact_version(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1]["dependencyConstraints"][0].update({
            "version": {"requires": "2.0.0"}
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM constraint coordinate"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_component_identity_is_verified(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["component"].update({"module": "actron-statechart"}))
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM component"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)


    def test_binary_magic_cannot_hide_behind_text_filename(self):
        self.declare("-sources.jar", archive({
            "Store.kt": class_bytes("actron/developer/Server")
        }), "documentation", "sources")
        self.collect()
        with self.assertRaisesRegex(ValueError, "Binary in documentation"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_variant_must_be_platform(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1]["attributes"].update({
            "org.gradle.category": "library"
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "platform variant"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_requires_both_api_and_runtime_variants(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"].pop())
        self.collect()
        with self.assertRaisesRegex(ValueError, "API/runtime platform variants missing"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_has_no_duplicate_constraints(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1]["dependencyConstraints"].append(
            metadata["variants"][1]["dependencyConstraints"][0]
        ))
        self.collect()
        with self.assertRaisesRegex(ValueError, "Duplicate Gradle BOM constraint"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)

    def test_gradle_bom_constraint_must_use_exact_group(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1]["dependencyConstraints"][0].update({
            "group": "other.group"
        }))
        self.collect()
        with self.assertRaisesRegex(ValueError, "BOM constraint coordinate"):
            validate_inventory(self.output, GROUP, VERSION, COVERED)


class ConsumerMetadataGateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.bom_metadata = bom(self.root, release_coordinates())
        production, tooling, suffixes = release_profile("mingwX64")
        suffix = suffixes[0]
        for module in production | tooling:
            root_folder, root_stem = coordinate(self.root, module)
            artifact = f"{module}-{suffix}"
            folder, stem = coordinate(self.root, artifact)
            root_targets = set()
            for target in RELEASE_TARGETS:
                target_production, target_tooling, target_suffixes = release_profile(target)
                if module in target_production | target_tooling:
                    root_targets.update(f"{module}-{suffix}" for suffix in target_suffixes)
            mutate_metadata(root_folder / (root_stem + ".module"), lambda metadata: metadata["variants"].extend([
                {"name": name, "available-at": {"module": name, "group": GROUP, "version": VERSION,
                                                "url": f"../../{name}/{VERSION}/{name}-{VERSION}.module"}}
                for name in sorted(root_targets)
            ]))
            cls = "actron/example/" + module.replace("-", "_")
            runtime = variant_payload(folder, stem + ".jar", archive({cls + ".class": class_bytes(cls)}))
            mutate_metadata(folder / (stem + ".module"), lambda metadata: metadata.update({
                "component": {"group": GROUP, "module": module, "version": VERSION,
                              "url": f"../../{module}/{VERSION}/{root_stem}.module"},
                "variants": [runtime],
            }))
            if module == "actron-statechart":
                self.folder, self.stem = folder, stem
                self.root_metadata = root_folder / (root_stem + ".module")
                self.target_metadata = folder / (stem + ".module")

    def scan(self):
        return subprocess.run(
            [sys.executable, str(Path(__file__).with_name("verify_metadata.py")), str(self.root),
             GROUP, VERSION, "mingwX64"], text=True, capture_output=True
        )

    def assert_rejection(self, diagnostic):
        result = self.scan()
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn(diagnostic, result.stderr)

    def test_valid_consumer_metadata_is_accepted(self):
        result = self.scan()
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_consumer_scanner_rejects_runtime_disguised_as_sources(self):
        hidden = variant_payload(self.folder, self.stem + "-sources.jar", archive({
            "actron/developer/Server.class": class_bytes("actron/developer/Server")
        }))
        mutate_metadata(self.folder / (self.stem + ".module"), lambda metadata: metadata["variants"].append(hidden))
        self.assert_rejection("Documentation classifier")

    def test_consumer_scanner_rejects_runtime_bom_dependency(self):
        mutate_metadata(self.bom_metadata, lambda metadata: metadata["variants"][1].update({
            "dependencies": [{"group": GROUP, "module": "actron-timetravel", "version": {"requires": VERSION}}]
        }))
        self.assert_rejection("constraint-only")


    def mutate_root_route(self, change):
        def mutate(metadata):
            variant = next(v for v in metadata["variants"] if v["available-at"]["module"] == self.folder.parent.name)
            variant["available-at"].update(change)
        mutate_metadata(self.root_metadata, mutate)

    def test_available_at_cannot_redirect_to_existing_tooling_payload(self):
        self.mutate_root_route({"url": f"../../actron-timetravel-mingwx64/{VERSION}/actron-timetravel-mingwx64-{VERSION}.module"})
        self.assert_rejection("available-at route")

    def test_available_at_must_use_exact_group(self):
        self.mutate_root_route({"group": "other.group"})
        self.assert_rejection("available-at coordinate")

    def test_available_at_must_use_exact_version(self):
        self.mutate_root_route({"version": "2.0.0"})
        self.assert_rejection("available-at coordinate")

    def test_available_at_cannot_add_unknown_platform_coordinate(self):
        def mutate(metadata):
            name = "actron-statechart-unknown"
            metadata["variants"].append({"name": name, "available-at": {
                "module": name, "group": GROUP, "version": VERSION,
                "url": f"../../{name}/{VERSION}/{name}-{VERSION}.module"
            }})
        mutate_metadata(self.root_metadata, mutate)
        self.assert_rejection("available-at coordinate")

    def test_available_at_cannot_remove_other_profile_route(self):
        mutate_metadata(self.root_metadata, lambda metadata: metadata["variants"].__setitem__(
            slice(None), [v for v in metadata["variants"] if v["available-at"]["module"] != "actron-statechart-jvm"]
        ))
        self.assert_rejection("available-at inventory")

    def test_redirected_variant_cannot_carry_local_dependencies(self):
        def mutate(metadata):
            variant = metadata["variants"][0]
            variant["dependencies"] = [{
                "group": "other.group", "module": "ordinary", "version": {"requires": VERSION}
            }]
        mutate_metadata(self.root_metadata, mutate)
        self.assert_rejection("redirected variant must not carry local payload or dependencies")

    def test_platform_component_backref_cannot_redirect_to_existing_tooling_metadata(self):
        mutate_metadata(self.target_metadata, lambda metadata: metadata["component"].update({
            "url": f"../../actron-timetravel/{VERSION}/actron-timetravel-{VERSION}.module"
        }))
        self.assert_rejection("component back-reference")

    def test_platform_component_cannot_declare_available_at(self):
        def mutate(metadata):
            metadata["variants"][0]["available-at"] = {
                "module": "actron-timetravel-mingwx64", "group": GROUP, "version": VERSION,
                "url": f"../../actron-timetravel-mingwx64/{VERSION}/actron-timetravel-mingwx64-{VERSION}.module",
            }
        mutate_metadata(self.target_metadata, mutate)
        self.assert_rejection("Platform metadata must not redirect")

    def test_root_component_cannot_have_backref(self):
        mutate_metadata(self.root_metadata, lambda metadata: metadata["component"].update({
            "url": f"../../actron-timetravel/{VERSION}/actron-timetravel-{VERSION}.module"
        }))
        self.assert_rejection("Root metadata must not have a component back-reference")

    def test_duplicate_json_key_is_not_silently_overwritten(self):
        original = self.root_metadata.read_text()
        key = f'"group": "{GROUP}"'
        self.assertIn(key, original)
        self.root_metadata.write_text(original.replace(key, f'"group": "other.group", {key}', 1))
        self.assert_rejection("Duplicate Gradle metadata key")

    def test_duplicate_json_key_in_gradle_bom_is_not_silently_overwritten(self):
        original = self.bom_metadata.read_text()
        key = f'"group": "{GROUP}"'
        self.assertIn(key, original)
        self.bom_metadata.write_text(original.replace(key, f'"group": "other.group", {key}', 1))
        self.assert_rejection("Duplicate Gradle metadata key")


if __name__ == "__main__":
    unittest.main()
