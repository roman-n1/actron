"""Read the JVM class and SourceFile names without loading any bytecode."""

import io
import struct


def identity(path):
    data = io.BytesIO(path.read_bytes())

    def read(n):
        part = data.read(n)
        if len(part) != n:
            raise ValueError(f"Truncated JVM class file: {path}")
        return part

    def u1():
        return read(1)[0]

    def u2():
        return struct.unpack(">H", read(2))[0]

    def u4():
        return struct.unpack(">I", read(4))[0]

    if read(4) != b"\xca\xfe\xba\xbe":
        raise ValueError(f"Not a JVM class file: {path}")
    read(4)  # compiler version
    size = u2()
    pool = {}
    i = 1
    while i < size:
        tag = u1()
        if tag == 1:  # CONSTANT_Utf8 (modified UTF-8)
            pool[i] = read(u2())
        elif tag == 7:
            pool[i] = u2()  # CONSTANT_Class
        elif tag in {8, 16, 19, 20}:
            read(2)
        elif tag in {3, 4, 9, 10, 11, 12, 17, 18}:
            read(4)
        elif tag in {5, 6}:  # long/double reserve two entries
            read(8)
            i += 1
        elif tag == 15:
            read(3)
        else:
            raise ValueError(f"Unknown constant tag {tag} in {path}")
        i += 1

    def attributes():
        for _ in range(u2()):
            name, length = u2(), u4()
            start = data.tell()
            yield pool[name], length
            data.seek(start + length)

    read(2)  # access flags
    cls = pool[pool[u2()]].decode("utf-8").replace("/", ".")
    read(2)  # super class
    read(u2() * 2)  # interfaces
    for _ in range(2):  # fields, then methods
        for _ in range(u2()):
            read(6)
            for _ in attributes():
                pass
    for name, length in attributes():
        if name == b"SourceFile" and length == 2:
            return cls, pool[u2()].decode("utf-8")
    return cls, ""
