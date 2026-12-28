import hashlib
from pathlib import Path
import sys

artifact, output = map(Path, sys.argv[1:])
digest, name = (artifact / "SHA256SUMS").read_text().split()
if name != "actron-ui.js":
    raise ValueError("unexpected artifact manifest")
data = (artifact / name).read_bytes()
if not data or b"\0" in data or hashlib.sha256(data).hexdigest() != digest:
    raise ValueError("invalid JS artifact")
output.write_text(
    "static const char actron_ui_js[] = {\n"
    + "".join(",".join(str(x) for x in data[i : i + 24]) + ",\n"
              for i in range(0, len(data), 24))
    + "0};\n"
)
print("Embedded exact Actron JS SHA256:", digest)
