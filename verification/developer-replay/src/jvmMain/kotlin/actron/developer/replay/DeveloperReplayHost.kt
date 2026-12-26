package actron.developer.replay

import kotlinx.serialization.json.JsonObject
import java.nio.file.Path

/**
 * Owner-run JVM host contract. The application supplies the registry and chooses
 * this main class at launch. An artifact is only data, never a class or command.
 */
fun inspectDeveloperReplayArtifact(
    args: Array<String>,
    registry: DeveloperReplayRegistry,
): JsonObject {
    val selected: Path = Path.of(args.single())
    return registry.inspectSelected(selected).toDeveloperReport()
}
