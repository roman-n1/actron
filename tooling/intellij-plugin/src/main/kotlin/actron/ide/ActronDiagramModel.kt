package actron.ide

import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonStringLiteral

internal data class ActronDiagramModel(
    val nodes: List<String>,
    val edges: List<DiagramEdge>,
    val active: Set<String>,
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

    return ActronDiagramModel(nodes, edges, active)
}
