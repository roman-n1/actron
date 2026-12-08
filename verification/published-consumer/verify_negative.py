"""An expected compile failure must diagnose every forbidden published API operation."""

import re
import sys
from collections import defaultdict
from pathlib import Path


fixture = Path(sys.argv[1])
output = Path(sys.argv[2]).read_text()
expected = {
    line: text.partition("// reject: ")[2].strip()
    for line, text in enumerate(fixture.read_text().splitlines(), 1)
    if "// reject: " in text
}
if not expected or not all(expected.values()):
    sys.exit("The negative fixture must declare non-empty rejection diagnostics")

# Never match a message on an adjacent line. Compiler diagnostics may be consecutive.
located_error = re.compile(r"^e: (.+\.kt):(\d+):\d+:? (.+)$")
diagnostics = defaultdict(list)
unexpected = []
for log_line in output.splitlines():
    match = located_error.match(log_line)
    if match:
        file, line, message = match.groups()
        line = int(line)
        if Path(file).name != fixture.name or line not in expected:
            unexpected.append(log_line)
        else:
            diagnostics[line].append(message)

missing = [
    f"{fixture.name}:{line}: expected {reason!r}, got {diagnostics[line]!r}"
    for line, reason in expected.items()
    if not any(reason.casefold() in diagnostic.casefold() for diagnostic in diagnostics[line])
]
if missing or unexpected:
    sys.exit("\n".join(missing + [f"Unexpected compiler error: {error}" for error in unexpected]))

print("Published adapter contracts reject all", len(expected), "forbidden operations")
