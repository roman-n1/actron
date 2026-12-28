import hashlib
import json
from pathlib import Path
import struct
import sys

artifact, extracted, manifest = map(Path, sys.argv[1:])
digest, name = (artifact / "SHA256SUMS").read_text().split()
if name != "actron-ui.js":
    raise ValueError("unexpected JS manifest")
js = (artifact / name).read_bytes()
assert hashlib.sha256(js).hexdigest() == digest
data = (extracted / "bin/ActronPiUi").read_bytes()
assert data[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", data, 18)[0] == 183
assert data.count(js + b"\0") == 1, "exact JS not embedded once"
model = json.loads(manifest.read_text())
assert model["application"]["id"] == "ActronPiUi"
assert model["platform"]["sdk"]["buildSdkVersion"] == "2.0.0.179"
assert model["platform"]["hwSpecification"]["arch"] == "aarch64"
components = {component["name"]: component for component in model["components"]}
assert set(components) == {"ActronPiUi", "libskia.so", "libSDL2-2.0.so.0", "libfreetype.so.6"}
assert components["ActronPiUi"]["digest"] == hashlib.sha256(data).hexdigest()
run = model["runConfigurations"]
assert len(run) == 1 and run[0]["eiid"] == "actron_pi_ui.ActronPiUi"
assert run[0]["path"] == "bin/ActronPiUi"
assert run[0]["autorun"] is False
print("Verified exact UI JS in packaged AArch64 binary, manifest and native dependencies")
