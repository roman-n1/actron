# Read-only MCP developer fixture (checkout only)

This is the first agent-facing slice of the existing Weather Inspector, not a
published Actron artifact or an MCP server running inside an app. It implements
three read-only tools over a **closed synthetic** City Search display receipt.
No production state, network listener, live attachment, command injection, reset,
raw recording import, replay, or automatic grant is exposed.

## Run the actual Store fixture and inspect it

From the repository root, with the project's normal JDK/Gradle prerequisites and Python 3.12:

```sh
./gradlew :weather:debugTools:jvmTest --tests '*WeatherMcpFixtureExportTest' \
  :weather:debugTools:exportWeatherMcpFixture
python3 -m venv /tmp/actron-mcp-venv
/tmp/actron-mcp-venv/bin/python -m pip install -r tooling/actron-mcp/requirements.txt
PYTHONDONTWRITEBYTECODE=1 /tmp/actron-mcp-venv/bin/python -m unittest discover -s tooling/actron-mcp -p 'test_*.py'
/tmp/actron-mcp-venv/bin/python tooling/actron-mcp/verify_fixture.py \
  examples/weather/debugTools/build/weather-mcp-fixture/receipt.json
```

The fixture's owner approves a developer-only `OfflineWeatherViewerRouter`
attachment before the Store starts. The actual Store runs City Search using a
synthetic repository and virtual time. The owner deliberately leaves the latest
snapshot slot unread across more than one commit. The resulting retained Loading
and Success displays pass the existing `WeatherLiveSearchSnapshot` codec's
graph/version/redaction admission, and the receipt includes the observed delivery
ordinals and drained watermark before the attachment is closed. No result or
query string, revision, coordinates, names or raw state enter the receipt.

The JVM exporter is on the test classpath, not the regular Weather debug-tools JAR.
The Python adapter uses the official [MCP Python SDK](https://github.com/modelcontextprotocol/python-sdk)
1.29.0, installed only into the developer host environment. The independent
SDK `ClientSession` verifies stdio negotiation (protocol `2025-11-25`), tool
listing, calls, rejection of unknown actions, retained displays and gaps.
It does not establish support for all protocol revisions or device platforms.

To register the server in a local MCP client, configure an explicit stdio command
with absolute paths to the Python interpreter, `server.py` and the generated
`receipt.json`. A typical client configuration (syntax varies by host):

```json
{
  "mcpServers": {
    "actron-fixture": {
      "command": "/tmp/actron-mcp-venv/bin/python",
      "args": ["/absolute/checkout/tooling/actron-mcp/server.py", "/absolute/checkout/examples/weather/debugTools/build/weather-mcp-fixture/receipt.json"]
    }
  }
}
```

The local path is an explicit startup selection, **not an MCP tool argument**.
The reader rejects oversize, malformed, incompatible, extra-field and non-closed
receipts. Its vocabulary is the one synthetic City Search definition version 19;
there is no arbitrary application recording or redaction implementation here.
The internal fixture receipt is an adapter test artifact, not a new
portable-recording or Inspector wire format. The host cannot create or alter an
Inspector grant. The tool responses are structured MCP results:

| Tool | Meaning |
| --- | --- |
| `actron_list_machines` | One fixture-scoped machine instance; definition and version. |
| `actron_get_state(instance)` | Last *observed* committed display, or explicit `not_observed`. Never a live state. |
| `actron_get_trace(instance, after, limit)` | At most 64 retained frames after the cursor, gaps within the returned interval, next cursor, completion status and drained watermark. |

On the MCP response (not Inspector wire), delivery ordinals, gap boundaries,
watermarks and cursor tokens are canonical decimal strings in the range from 0 to
Kotlin `Long.MAX_VALUE`; pass `next_after` back unchanged. This avoids adjacent
64-bit values collapsing in JavaScript clients. Transition indices remain small
integers. A frame's transition indices come from a single committed decision's canonical
display projection (not cumulative coverage). An ordinal is assigned by the
attachment's bounded observation queue, **not** by the Store. A gap means unseen
observations, not missing or erroneous machine transitions. The reader cannot
recover omitted frames or infer unobserved guards, commands or causes.

Next step: use the same read-side tools on an actual protected live Inspector
session, with explicit fresh local authorization, immutable instance identities,
read-only projection and revocation as the session closes. Do not bypass
redaction, copy raw application state into the host, or allow the MCP tool to
approve itself. A future test-only intent/replay capability must remain explicitly
separate from this read-only surface.
