"""Additional headless KMP coordinates used by CI and release verification."""
import sys

HEADLESS = {
    "actron-statechart", "actron-persistence",
}
TOOLS = {"actron-test", "actron-timetravel"}
COMPOSE = {"actron-compose", "actron-timetravel-compose"}
DECOMPOSE = {"actron-decompose"}
ADDITIONAL = {
    # Publication name, Maven suffix, can execute the consumer on the CI host, Decompose.
    "iosX64": ("IosX64", "iosx64", False, True),
    "macosArm64": ("MacosArm64", "macosarm64", True, True),
    "linuxX64": ("LinuxX64", "linuxx64", True, True),
    "linuxArm64": ("LinuxArm64", "linuxarm64", False, True),
    "mingwX64": ("MingwX64", "mingwx64", True, False),
    "tvosArm64": ("TvosArm64", "tvosarm64", False, True),
    "tvosSimulatorArm64": ("TvosSimulatorArm64", "tvossimulatorarm64", False, True),
    "watchosArm64": ("WatchosArm64", "watchosarm64", False, True),
    "watchosDeviceArm64": ("WatchosDeviceArm64", "watchosdevicearm64", False, False),
    "watchosSimulatorArm64": ("WatchosSimulatorArm64", "watchossimulatorarm64", False, True),
    "wasmWasi": ("WasmWasi", "wasm-wasi", True, False),
}


def modules_for(target):
    _, _, _, decompose = ADDITIONAL[target]
    return HEADLESS | TOOLS | (DECOMPOSE if decompose else set()) | (COMPOSE if target == "macosArm64" else set())


RELEASE_TARGETS = ("jvm", "android", "js", "wasm", "ios", *ADDITIONAL)


def release_profile(target):
    """One authoritative production/tooling/target inventory for published binary checks."""
    production = HEADLESS | DECOMPOSE | {"actron-compose"}
    tooling = TOOLS | {"actron-timetravel-compose"}
    if target in {"jvm", "android"}:
        production.add("actron-diagnostics-sdk")
    if target == "android":
        production.add("actron-diagnostics-crashlytics")
    if target in ADDITIONAL:
        _, suffix, _, _ = ADDITIONAL[target]
        tooling = TOOLS | {"actron-timetravel-compose"} if target == "macosArm64" else TOOLS
        production = modules_for(target) - tooling
        suffixes = [suffix]
    else:
        suffixes = {"jvm": ["jvm"], "android": ["android"], "js": ["js"], "wasm": ["wasm-js"], "ios": ["iosarm64", "iossimulatorarm64"]}[target]
    return production, tooling, suffixes


def release_variant_inventory():
    """Exact platform artifact identities for every root module."""
    inventory = {}
    for target in RELEASE_TARGETS:
        production, tooling, suffixes = release_profile(target)
        for module in production | tooling:
            inventory.setdefault(module, set()).update(f"{module}-{suffix}" for suffix in suffixes)
    return inventory


def release_coordinates():
    inventory = release_variant_inventory()
    return {"actron-bom"} | set(inventory) | set().union(*inventory.values())


if __name__ == "__main__":
    if sys.argv[1] == "targets":
        print(*ADDITIONAL)
    else:
        publication, _, runnable, _ = ADDITIONAL[sys.argv[1]]
        print(publication, "test" if runnable else "compile")
        print(*sorted(modules_for(sys.argv[1])))
