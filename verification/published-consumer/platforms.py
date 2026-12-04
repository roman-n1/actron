"""Additional headless KMP coordinates used by CI and release verification."""
import sys

HEADLESS = {
    "actron-core", "actron-diagnostics", "actron-logging", "actron-message",
    "actron-observability", "actron-persistence", "actron-statechart",
}
TOOLS = {"actron-test", "actron-statechart-test", "actron-timetravel", "actron-timetravel-test"}
COMPOSE = {"actron-compose", "actron-statechart-compose", "actron-timetravel-compose"}
DECOMPOSE = {"actron-decompose", "actron-decompose-session"}
ADDITIONAL = {
    # Publication name, Maven suffix, can execute the consumer on the CI host, Decompose.
    "iosX64": ("IosX64", "iosx64", False, True),
    "macosArm64": ("MacosArm64", "macosarm64", True, True),
    "linuxX64": ("LinuxX64", "linuxx64", True, False),
    "linuxArm64": ("LinuxArm64", "linuxarm64", False, False),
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


if __name__ == "__main__":
    if sys.argv[1] == "targets":
        print(*ADDITIONAL)
    else:
        publication, _, runnable, _ = ADDITIONAL[sys.argv[1]]
        print(publication, "test" if runnable else "compile")
        print(*sorted(modules_for(sys.argv[1])))
