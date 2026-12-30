"""Read the narrow declaration/qualified-name boundary of Kotlin KLIB PackageFragment.

Field numbers are the Kotlin compiler's metadata.proto (PackageFragment 1/2/4,
StringTable 1, QualifiedNameTable 1, QualifiedName 1/2/3, Class fq_name 3).
Unknown ordinary fields are skipped by protobuf wire type; corrupt metadata fails
closed. No source reconstruction or whole protobuf/IR engine is needed. The
qualified-name table is conservative evidence of type references, and class
records are declarations. Top-level overload signatures are not reconstructed.
"""


def varint(data, pos):
    value = 0
    for shift in range(0, 70, 7):
        if pos >= len(data):
            raise ValueError("Truncated protobuf varint")
        byte = data[pos]
        pos += 1
        value |= (byte & 127) << shift
        if not byte & 128:
            if value > (1 << 64) - 1:
                raise ValueError("Oversized protobuf varint")
            return value, pos
    raise ValueError("Oversized protobuf varint")


def fields(data):
    result = {}
    pos = 0
    while pos < len(data):
        key, pos = varint(data, pos)
        number, wire = key >> 3, key & 7
        if number == 0:
            raise ValueError("Invalid protobuf field")
        if wire == 0:
            value, pos = varint(data, pos)
        elif wire == 2:
            length, pos = varint(data, pos)
            if pos + length > len(data):
                raise ValueError("Truncated protobuf field")
            value = data[pos:pos + length]
            pos += length
        elif wire in (1, 5):
            length = 8 if wire == 1 else 4
            if pos + length > len(data):
                raise ValueError("Truncated protobuf fixed field")
            value = data[pos:pos + length]
            pos += length
        else:
            raise ValueError("Unsupported protobuf wire type")
        result.setdefault(number, []).append(value)
    return result


def single(value, key, kind, default=None):
    matches = value.get(key, [])
    if not matches and default is not None:
        return default
    if len(matches) != 1 or type(matches[0]) is not kind:
        raise ValueError(f"Invalid Kotlin metadata field {key}")
    return matches[0]


def symbols(fragment):
    top = fields(fragment)
    strings = fields(single(top, 1, bytes, b"")).get(1, [])
    table = fields(single(top, 2, bytes, b"")).get(1, [])
    if any(type(value) is not bytes for value in strings + table):
        raise ValueError("Invalid Kotlin name table")
    strings = [value.decode("utf-8") for value in strings]
    names = [fields(value) for value in table]
    cache = {}

    def resolve(index):
        if index in cache:
            return cache[index]
        chain, seen = [], set()
        current = index
        while True:
            if current >= len(names) or current in seen or len(chain) >= 128:
                raise ValueError("Invalid Kotlin qualified name")
            seen.add(current)
            entry = names[current]
            short = single(entry, 2, int)
            kind = single(entry, 3, int, 1)  # default PACKAGE
            if short >= len(strings) or kind not in (0, 1, 2):
                raise ValueError("Invalid Kotlin qualified name component")
            chain.append((strings[short], kind))
            parent = single(entry, 1, int, (1 << 64) - 1)
            if parent in ((1 << 64) - 1, (1 << 32) - 1):
                break
            current = parent
        packages, classes = [], []
        for short, kind in reversed(chain):
            if kind == 1:
                if classes:
                    raise ValueError("Package inside a Kotlin class name")
                packages.append(short)
            else:
                classes.append(short)
        result = ("/".join(packages + ["$".join(classes)]), bool(classes))
        cache[index] = result
        return result

    definitions, references = set(), set()
    for index in range(len(names)):
        name, is_class = resolve(index)
        if is_class:
            references.add(name)
    for value in top.get(4, []):
        if type(value) is not bytes:
            raise ValueError("Invalid Kotlin class declaration")
        name, is_class = resolve(single(fields(value), 3, int))
        if not is_class:
            raise ValueError("Kotlin class points to a package")
        definitions.add(name)
    return definitions, references
