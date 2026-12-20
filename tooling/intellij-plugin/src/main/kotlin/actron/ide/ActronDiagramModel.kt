package actron.ide

import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonNumberLiteral
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonStringLiteral

internal data class ActronDiagramModel(
    val nodes: List<String>,
    val edges: List<DiagramEdge>,
    val active: Set<String>,
    val observedTransitions: Set<String>,
)

internal fun readDiagram(
    file: JsonFile,
    model: JsonObject,
): ActronDiagramModel {
    val nodes =
        buildList<String> {
            for (entry in ActronModel.objects(model, "states")) ActronModel.text(entry, "id") { add(it) }
        }
    val edges =
        buildList<DiagramEdge> {
            for (entry in ActronModel.objects(model, "transitions")) {
                ActronModel.text(entry, "id") { id ->
                    ActronModel.text(entry, "source") { source ->
                        ActronModel.text(entry, "target") { target ->
                            var label = ""
                            ActronModel.text(entry, "trigger") { label = it }
                            add(DiagramEdge(id, source, target, label))
                        }
                    }
                }
            }
        }
    val active =
        buildSet<String> {
            ActronModel.withRoot(file) { root ->
                val array = root.findProperty("active")?.value as? JsonArray ?: return@withRoot
                addAll(array.valueList.filterIsInstance<JsonStringLiteral>().map { it.value })
            }
        }

    var observedTransitions = emptySet<String>()
    ActronModel.withRoot(file) { root -> observedTransitions = readObservedTransitions(root, edges) }
    return ActronDiagramModel(nodes, edges, active, observedTransitions)
}

/** Only use reports embedded with their own model, never match names or endpoints. */
private fun readObservedTransitions(
    root: JsonObject,
    edges: List<DiagramEdge>,
): Set<String> {
    val coverage = root.findProperty("coverage")?.value as? JsonObject ?: return emptySet()
    val values = coverage.findProperty("coveredTransitions")?.value as? JsonArray ?: return emptySet()
    if (values.valueList.isEmpty() || values.valueList.size > edges.size) return emptySet()
    val literals = values.valueList.filterIsInstance<JsonNumberLiteral>()
    if (literals.size != values.valueList.size) return emptySet()

    val declarations = edges.groupingBy { it.id }.eachCount()
    val observed = mutableSetOf<String>()
    for (literal in literals) {
        val number = literal.text.toIntOrNull()?.takeIf { it >= 0 } ?: return emptySet()
        val key = "transition:$number"
        if (declarations[key] != 1 || !observed.add(key)) return emptySet()
    }
    return observed
}
