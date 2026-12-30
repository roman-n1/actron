"""One fail-closed publication-role and constraint-only BOM contract.

The Gradle variant's attributes, not the file classifier alone, determine
whether an artifact is documentation. Even genuine documentation is checked
for binary content so that a separately addressable Maven classifier cannot
conceal executable code. Both ordinary consumer and exact staging checks use
these rules.
"""
import json
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

NS = {"m": "http://maven.apache.org/POM/4.0.0"}
DOCUMENTATION_CLASSIFIERS = ("sources", "javadoc")
BINARY_SUFFIXES = frozenset({
    ".class", ".jar", ".aar", ".klib", ".zip", ".dex", ".wasm", ".so",
    ".dylib", ".dll", ".exe", ".knm", ".knd", ".knt", ".kotlin_metadata",
    ".kotlin_module",
})
BINARY_MAGICS = (
    b"\xca\xfe\xba\xbe", b"PK\x03\x04", b"PK\x05\x06",
    b"\x7fELF", b"\x00asm", b"dex\n", b"\xfe\xed\xfa\xce",
    b"\xfe\xed\xfa\xcf", b"\xce\xfa\xed\xfe", b"\xcf\xfa\xed\xfe",
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_module_metadata(path):
    """Reject ambiguous JSON models rather than relying on last-key-wins parsing."""
    def unique_keys(pairs):
        values = {}
        for key, value in pairs:
            require(key not in values, f"Duplicate Gradle metadata key: {path.name}/{key}")
            values[key] = value
        return values
    return json.loads(path.read_text(), object_pairs_hook=unique_keys)


def metadata_route(artifact, version):
    """Canonical Maven sibling coordinate path from an artifact/version folder."""
    return f"../../{artifact}/{version}/{artifact}-{version}.module"


def verify_module_routes(metadata, module, artifact, group, version, expected_targets, folder):
    """Keep KMP root/platform redirects inside the verified module/version inventory.

    All declared routes are verified, including variants outside a partial
    consumer publication. Only the current profile must have its actual
    target files locally; the Central inventory checks all profiles together.
    """
    component = metadata["component"]
    require(
        component.get("group") == group and component.get("module") == module
        and component.get("version") == version,
        f"Gradle component coordinate mismatch: {artifact}",
    )
    if artifact != module:
        require(
            artifact in expected_targets and component.get("url") == metadata_route(module, version),
            f"Gradle component back-reference mismatch: {artifact}",
        )
        require((folder / component["url"]).is_file(), f"Missing root metadata: {artifact}")
        require(
            not any("available-at" in variant for variant in metadata["variants"]),
            f"Platform metadata must not redirect: {artifact}",
        )
        return

    require("url" not in component, f"Root metadata must not have a component back-reference: {module}")
    seen = set()
    for variant in metadata["variants"]:
        if "available-at" not in variant:
            continue
        link = variant["available-at"]
        target = link.get("module")
        require(
            target in expected_targets and link.get("group") == group and link.get("version") == version,
            f"Gradle available-at coordinate mismatch: {module}/{target}",
        )
        require(
            link == {"module": target, "group": group, "version": version,
                     "url": metadata_route(target, version)},
            f"Gradle available-at route mismatch: {module}/{target}",
        )
        require(
            not {"files", "dependencies", "dependencyConstraints"}.intersection(variant),
            f"Gradle redirected variant must not carry local payload or dependencies: {module}/{target}",
        )
        seen.add(target)
    require(seen == expected_targets, f"Gradle available-at inventory mismatch: {module}")


def documentation_payload(variant, item, stem):
    """Classify a declared payload; reject conflicts rather than guess its role."""
    url = item["url"]
    require(isinstance(url, str) and Path(url).name == url, f"Nonlocal metadata payload path: {stem}/{url}")
    attributes = variant.get("attributes", {})
    category = attributes.get("org.gradle.category")
    docstype = attributes.get("org.gradle.docstype")
    classifier = next((name for name in DOCUMENTATION_CLASSIFIERS if url.endswith(f"-{name}.jar")), None)
    if category == "documentation":
        require(
            classifier is not None and docstype == classifier and url == f"{stem}-{classifier}.jar",
            f"Documentation classifier does not match Gradle category/docstype: {url}",
        )
        return True
    require(
        classifier is None and docstype is None,
        f"Documentation classifier declared by a non-documentation variant: {url}",
    )
    require(category == "library", f"Unexpected Gradle payload category: {stem}/{category}")
    return False


def verify_documentation_archives(folder, stem):
    """Check all classifiers, including unreferenced Maven javadoc/source jars."""
    for classifier in DOCUMENTATION_CLASSIFIERS:
        path = folder / f"{stem}-{classifier}.jar"
        if not path.exists():
            continue
        try:
            with zipfile.ZipFile(path) as documents:
                for entry in documents.infolist():
                    if entry.is_dir():
                        continue
                    label = f"{path.name}!/{entry.filename}"
                    require(
                        Path(entry.filename).suffix.lower() not in BINARY_SUFFIXES,
                        f"Binary in documentation: {label}",
                    )
                    with documents.open(entry) as stream:
                        require(
                            not stream.read(8).startswith(BINARY_MAGICS),
                            f"Binary in documentation: {label}",
                        )
        except (OSError, zipfile.BadZipFile) as error:
            raise ValueError(f"Unreadable documentation archive: {path.name}") from error


def verify_bom(folder, group, version, covered_coordinates):
    """Validate Maven and Gradle models against the same authoritative inventory."""
    stem = f"actron-bom-{version}"
    bom = ET.parse(folder / f"{stem}.pom").getroot()
    require(
        bom.findtext("m:groupId", namespaces=NS) == group
        and bom.findtext("m:artifactId", namespaces=NS) == "actron-bom"
        and bom.findtext("m:version", namespaces=NS) == version
        and bom.findtext("m:packaging", namespaces=NS) == "pom",
        "BOM POM coordinate or packaging mismatch",
    )
    require(
        not bom.findall("m:dependencies/m:dependency", NS)
        and bom.find("m:parent", NS) is None and bom.find("m:profiles", NS) is None,
        "BOM POM must be constraint-only",
    )
    expected = {"actron-bom"}
    for constraint in bom.findall("m:dependencyManagement/m:dependencies/m:dependency", NS):
        require(constraint.findtext("m:groupId", namespaces=NS) == group, "Unexpected BOM group")
        require(constraint.findtext("m:version", namespaces=NS) == version, "Unexpected BOM version")
        artifact = constraint.findtext("m:artifactId", namespaces=NS)
        require(artifact and artifact not in expected, "Duplicate or absent BOM artifact")
        require(
            len(constraint) == 3 and {child.tag for child in constraint} == {
                f"{{{NS['m']}}}groupId", f"{{{NS['m']}}}artifactId", f"{{{NS['m']}}}version",
            },
            "Unexpected BOM constraint modifiers",
        )
        expected.add(artifact)
    require(
        expected == covered_coordinates,
        f"BOM binary-check coverage mismatch: missing {expected - covered_coordinates}, stale {covered_coordinates - expected}",
    )

    metadata = load_module_metadata(folder / f"{stem}.module")
    component = metadata["component"]
    require(
        component.get("group") == group and component.get("module") == "actron-bom"
        and component.get("version") == version and "url" not in component,
        "BOM component mismatch",
    )
    usages = set()
    for variant in metadata["variants"]:
        attributes = variant.get("attributes", {})
        usage = attributes.get("org.gradle.usage")
        require(
            attributes.get("org.gradle.category") == "platform"
            and usage in {"java-api", "java-runtime"} and usage not in usages,
            "BOM must publish exactly one API and runtime platform variant",
        )
        usages.add(usage)
        require(
            not {"dependencies", "files", "available-at"}.intersection(variant),
            "Gradle BOM must be constraint-only",
        )
        seen = set()
        for constraint in variant.get("dependencyConstraints", []):
            artifact = constraint.get("module")
            require(
                constraint.get("group") == group and constraint.get("version") == {"requires": version}
                and set(constraint) == {"group", "module", "version"},
                "BOM constraint coordinate mismatch",
            )
            require(artifact not in seen, "Duplicate Gradle BOM constraint")
            seen.add(artifact)
        require(seen == expected - {"actron-bom"}, "BOM constraint inventory mismatch")
    require(usages == {"java-api", "java-runtime"}, "BOM API/runtime platform variants missing")
    return expected
