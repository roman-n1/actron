"""Fail closed when developer capture/control code reaches a production publication.

JVM/Android: inspect actual binary class identities and symbolic type references,
including nested AAR jars. Match tooling-owned classes from the same publication
rather than banning the shared actron.timetravel checkpoint namespace. KLIB and
common metadata: inspect declared and referenced class names in Kotlin PackageFragment
metadata and reject developer-only namespace markers in linkdata and IR.
The existing Maven graph gate is still required; none of this is a proof against
arbitrary obfuscation or an app deliberately adding its own network exporter.
"""
from dataclasses import dataclass, field
import io
from pathlib import Path
import re
import struct
import zipfile

from klib_symbols import symbols as klib_symbols

DEVELOPER_PREFIXES = (
    "actron/developer/", "actron/timetravel/inspect/", "actron/timetravel/compose/",
    "actron/timetravel/test/", "actron/statechart/test/", "actron/test/",
)
FORBIDDEN_PREFIXES = DEVELOPER_PREFIXES + (
    "io/ktor/server/", "io/modelcontextprotocol/", "org/java_websocket/server/",
    "com/sun/net/httpserver/",
)
SOCKET_TYPES = frozenset({
    "java/net/ServerSocket", "java/net/Socket", "java/net/DatagramSocket",
    "javax/net/ssl/SSLServerSocket", "javax/net/ssl/SSLSocket",
    "java/nio/channels/ServerSocketChannel", "java/nio/channels/SocketChannel",
    "java/nio/channels/DatagramChannel",
})
METADATA_MARKERS = tuple(
    marker for prefix in DEVELOPER_PREFIXES
    for marker in (prefix.encode(), prefix.rstrip("/").replace("/", ".").encode())
)
DESCRIPTOR_TYPES = re.compile(rb"L([A-Za-z0-9_$/-]+)(?:;|<)")
MULTI_RELEASE = re.compile(r"^META-INF/versions/\d+/")
MAX_NESTED_BYTES = 128 * 1024 * 1024
MAX_CLASS_BYTES = 8 * 1024 * 1024


@dataclass
class Evidence:
    definitions: set[str] = field(default_factory=set)
    references: set[str] = field(default_factory=set)
    metadata_hits: set[str] = field(default_factory=set)


def class_symbols(data):
    """Read CONSTANT_Class and descriptor types; trust declared name, not zip path."""
    if len(data) < 10 or data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("Invalid JVM class header")
    count = struct.unpack_from(">H", data, 8)[0]
    utf8, classes = {}, {}
    index, pos = 1, 10
    fixed_sizes = {3: 4, 4: 4, 5: 8, 6: 8, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
                   15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    try:
        while index < count:
            tag = data[pos]
            pos += 1
            if tag == 1:
                size = struct.unpack_from(">H", data, pos)[0]
                pos += 2
                if pos + size > len(data):
                    raise ValueError("Truncated JVM UTF8 entry")
                utf8[index] = data[pos:pos + size]
                pos += size
            elif tag == 7:
                classes[index] = struct.unpack_from(">H", data, pos)[0]
                pos += 2
            else:
                pos += fixed_sizes[tag]
                if tag in (5, 6):
                    index += 1
            index += 1
        this_class = struct.unpack_from(">H", data, pos + 2)[0]
        defined = utf8[classes[this_class]].decode("ascii", errors="replace")
        refs = set()
        for name_index in classes.values():
            value = utf8[name_index]
            if value.startswith(b"["):
                refs.update(part.decode("ascii") for part in DESCRIPTOR_TYPES.findall(value))
            else:
                refs.add(value.decode("ascii", errors="replace"))
        for value in utf8.values():
            refs.update(part.decode("ascii") for part in DESCRIPTOR_TYPES.findall(value))
        return defined, refs
    except (IndexError, KeyError, struct.error) as error:
        raise ValueError("Invalid JVM constant pool") from error


def metadata_entry(name):
    return ("/linkdata/" in name or "/ir/" in name or
            name.endswith((".knm", ".knd", ".knt", ".kotlin_metadata", ".kotlin_module")))


def scan_markers(stream, evidence, location):
    overlap = max(map(len, METADATA_MARKERS)) - 1
    suffix = b""
    while True:
        block = stream.read(1024 * 1024)
        if not block:
            return
        chunk = suffix + block
        for marker in METADATA_MARKERS:
            if marker in chunk:
                evidence.metadata_hits.add(f"{location}: {marker.decode()}")
        suffix = chunk[-overlap:]


def inspect_archive(archive, evidence, location, depth=0):
    if depth > 2:
        raise ValueError(f"Unsupported nested jar depth: {location}")
    for entry in archive.infolist():
        name = entry.filename
        if entry.is_dir():
            continue
        label = f"{location}!/{name}"
        if name.endswith(".class"):
            if entry.file_size > MAX_CLASS_BYTES:
                raise ValueError(f"Oversized JVM class: {label}")
            defined, refs = class_symbols(archive.read(entry))
            exposed = MULTI_RELEASE.sub("", name).removesuffix(".class")
            if defined != exposed:
                raise ValueError(f"Binary class identity differs from archive path: {label}: {defined}")
            evidence.definitions.add(defined)
            evidence.references.update(refs)
        elif name.endswith(".jar"):
            if entry.file_size > MAX_NESTED_BYTES:
                raise ValueError(f"Oversized nested jar: {label}")
            with zipfile.ZipFile(io.BytesIO(archive.read(entry))) as nested:
                inspect_archive(nested, evidence, label, depth + 1)
        elif metadata_entry(name):
            for marker in METADATA_MARKERS:
                if marker in name.encode():
                    evidence.metadata_hits.add(f"{label}: {marker.decode()}")
            if name.endswith(".knm"):
                if entry.file_size > MAX_CLASS_BYTES:
                    raise ValueError(f"Oversized Kotlin metadata: {label}")
                try:
                    declared, referenced = klib_symbols(archive.read(entry))
                except ValueError as error:
                    raise ValueError(f"Invalid Kotlin metadata: {label}: {error}") from error
                evidence.definitions.update(declared)
                evidence.references.update(referenced)
            with archive.open(entry) as stream:
                scan_markers(stream, evidence, label)


def inspect_payload(path):
    evidence = Evidence()
    try:
        with zipfile.ZipFile(path) as archive:
            inspect_archive(archive, evidence, Path(path).name)
    except (OSError, zipfile.BadZipFile) as error:
        raise ValueError(f"Unreadable binary publication: {path}") from error
    return evidence


def verify_binary_boundary(production_payloads, tooling_payloads):
    tooling_classes = set()
    for path in sorted(set(tooling_payloads)):
        tooling_classes.update(value for value in inspect_payload(path).definitions if value.startswith("actron/"))
    count = 0
    for module, path in sorted(set(production_payloads)):
        evidence = inspect_payload(path)
        symbols = evidence.definitions | evidence.references
        leaked = symbols & tooling_classes
        forbidden = {name for name in symbols if name in SOCKET_TYPES or name.startswith(FORBIDDEN_PREFIXES)}
        if leaked or forbidden or evidence.metadata_hits:
            details = sorted(leaked | forbidden | evidence.metadata_hits)
            raise ValueError(f"Release binary boundary violated in {module}/{Path(path).name}: {details[:12]}")
        count += 1
    if count == 0:
        raise ValueError("No production binary payloads were checked")
    return count
