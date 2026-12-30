"""Validate real publications, dependency coordinates and the production/debug boundary."""
import hashlib
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from platforms import release_coordinates, release_profile, release_variant_inventory
from publication_metadata import (documentation_payload, load_module_metadata, verify_bom,
                                  verify_documentation_archives, verify_module_routes)
from release_boundary import verify_binary_boundary

if not __debug__:
    raise SystemExit("Release metadata verification requires Python assertions enabled")

repo, group, version, target = Path(sys.argv[1]), *sys.argv[2:]
production, tooling, suffixes = release_profile(target)
modules = production | tooling
variant_inventory = release_variant_inventory()
ns = {"m": "http://maven.apache.org/POM/4.0.0"}
edges = {module: set() for module in modules}
production_payloads, tooling_payloads = set(), set()

# Validate matching Maven and Gradle BOM constraints, including coordinates
# outside this consumer's platform coverage.
bom_folder = repo / group.replace(".", "/") / "actron-bom" / version
managed = verify_bom(bom_folder, group, version, release_coordinates()) - {"actron-bom"}
diagnostic_adapters = {"actron-diagnostics-sdk", "actron-diagnostics-crashlytics"}

retired = {
    "actron-core", "actron-observability", "actron-statechart-compose",
    "actron-statechart-test", "actron-timetravel-test", "actron-decompose-session",
    "actron-message", "actron-logging",
}

def artifact_family(name, family):
    return name == family or name.startswith(family + "-")

def retired_artifact(name):
    if any(artifact_family(name, adapter) for adapter in diagnostic_adapters):
        return False
    return artifact_family(name, "actron-diagnostics") or any(artifact_family(name, old) for old in retired)

assert not any(retired_artifact(name) for name in managed), "BOM exposes a retired artifact"

def dependency(owner, dependency_group, name, dependency_version):
    assert not name.startswith("koma-"), (owner, "legacy Koma dependency", name)
    assert not retired_artifact(name), (owner, "retired Actron artifact", name)
    assert not (dependency_group == "co.touchlab" and name.startswith("kermit")), (owner, "Kermit in Actron publication", name)
    if owner in production:
        assert not (dependency_group == "io.ktor" and name.startswith("ktor-server")), (owner, "server dependency", name)
        assert not dependency_group.startswith("io.modelcontextprotocol"), (owner, "MCP dependency", name)
    if owner == "actron-statechart":
        assert not any(artifact_family(name, adapter) for adapter in diagnostic_adapters), (owner, "SDK adapter in StateChart", name)
        assert not dependency_group.startswith(("io.opentelemetry", "io.sentry", "com.google.firebase")), (owner, "vendor SDK in StateChart", name)
    if not name.startswith("actron-"):
        return
    assert dependency_group == group, (owner, "wrong dependency group", dependency_group, name)
    assert dependency_version == version, (owner, "wrong dependency version", name, dependency_version)
    # Prefer the longest prefix: actron-timetravel-compose is not actron-timetravel.
    base = max((module for module in modules if name == module or name.startswith(module + "-")), key=len, default=None)
    assert base is not None, (owner, "unknown Actron artifact", name)
    edges[owner].add(base)

for module in sorted(modules):
    for artifact in [module] + [module + "-" + suffix for suffix in suffixes]:
        folder = repo / group.replace(".", "/") / artifact / version
        stem = artifact + "-" + version
        pom = ET.parse(folder / (stem + ".pom")).getroot()
        assert pom.findtext("m:groupId", namespaces=ns) == group, artifact
        assert pom.findtext("m:artifactId", namespaces=ns) == artifact, artifact
        assert pom.findtext("m:version", namespaces=ns) == version, artifact
        assert pom.findtext("m:name", namespaces=ns) == "Actron", artifact
        for item in pom.findall("m:dependencies/m:dependency", ns):
            dependency(module, item.findtext("m:groupId", namespaces=ns), item.findtext("m:artifactId", namespaces=ns), item.findtext("m:version", namespaces=ns))
        metadata = load_module_metadata(folder / (stem + ".module"))
        verify_module_routes(metadata, module, artifact, group, version, variant_inventory[module], folder)
        if module == "actron-compose":
            assert not any(folder.glob("*-kotlin_resources.kotlin_resources.zip")), (
                artifact, "unexpected Compose resources archive"
            )
            assert not any("ResourcesElements" in variant["name"] for variant in metadata["variants"]), (
                artifact, "unexpected Compose resources variant"
            )
        for variant in metadata["variants"]:
            attributes = variant.get("attributes", {})
            if attributes.get("org.jetbrains.kotlin.platform.type") == "jvm":
                assert attributes.get("org.gradle.jvm.version") == 11, (artifact, "JVM baseline must not depend on build JDK", attributes)
            for item in variant.get("dependencies", []):
                dependency(module, item["group"], item["module"], item.get("version", {}).get("requires"))
            for item in variant.get("files", []):
                documentation = documentation_payload(variant, item, stem)
                payload = folder / item["url"]
                assert payload.is_file(), (artifact, "missing payload", item["url"])
                assert payload.stat().st_size == item["size"], (artifact, "payload size", item["url"])
                assert hashlib.sha256(payload.read_bytes()).hexdigest() == item["sha256"], (artifact, "payload hash", item["url"])
                runtime_formats = {".jar", ".aar", ".klib"}
                if module in production and not documentation:
                    assert payload.suffix in runtime_formats, (artifact, "unverified production payload format", payload.name)
                    production_payloads.add((module, payload))
                elif payload.suffix in runtime_formats and not documentation:
                    tooling_payloads.add(payload)
                if target == "jvm" and payload.suffix == ".jar":
                    with zipfile.ZipFile(payload) as jar:
                        for name in jar.namelist():
                            assert not name.startswith("koma/"), (artifact, "legacy Koma package", name)
                            if name.endswith(".class"):
                                assert int.from_bytes(jar.read(name)[6:8], "big") <= 55, (artifact, "bytecode newer than Java 11", name)

        verify_documentation_archives(folder, stem)

for module in production:
    visited, pending = set(), [module]
    while pending:
        node = pending.pop()
        if node in visited:
            continue
        visited.add(node)
        pending.extend(edges[node])
    assert visited.isdisjoint(tooling), (module, "tooling in published production graph", visited & tooling)
    if module not in diagnostic_adapters:
        assert visited.isdisjoint(diagnostic_adapters), (module, "optional telemetry adapter in default production graph", visited & diagnostic_adapters)
checked = verify_binary_boundary(production_payloads, tooling_payloads)
print(f"Physical release boundary verified in {checked} production binary payloads on {target}")
print("Validated Maven POMs, Gradle metadata and payload hashes for", len(modules), "modules on", target)
