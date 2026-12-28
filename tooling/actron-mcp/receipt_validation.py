"""SDK-free validation primitives shared by the read-only receipt adapters."""

MAX_BYTES = 64 * 1024
MAX_ORDINAL = 2**63 - 1
MAX_PAGE = 64


def require(condition):
    if not condition:
        raise ValueError("Invalid synthetic Inspector receipt")


def object_with(value, fields):
    require(isinstance(value, dict) and value.keys() == set(fields))
    return value


def bounded_int(value, lower, upper):
    require(type(value) is int and lower <= value <= upper)
    return value


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result)
        result[key] = value
    return result
