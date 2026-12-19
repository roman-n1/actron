package actron.ide

import com.intellij.json.psi.JsonFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import java.io.File

internal const val CITY_SEARCH_SOURCE =
    "examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt"
private const val CITY_SEARCH_EXPORT = "examples/weather/debugTools/build/city-search-preview/city-search.actron.json"

/** Exact example binding only: never searches the project or launches a task when a file opens. */
internal fun withCitySearchPreviewPath(
    projectDirectory: File,
    selectedSource: File,
    accept: (File) -> Unit,
): Boolean {
    val root = runCatching { checkNotNull(projectDirectory.canonicalFile) }.getOrNull() ?: return false
    val knownSource = runCatching { checkNotNull(File(root, CITY_SEARCH_SOURCE).canonicalFile) }.getOrNull() ?: return false
    val selected = runCatching { checkNotNull(selectedSource.canonicalFile) }.getOrNull() ?: return false
    if (knownSource != selected || !selected.toPath().startsWith(root.toPath())) return false
    val export = runCatching { checkNotNull(File(root, CITY_SEARCH_EXPORT).canonicalFile) }.getOrNull() ?: return false
    if (!export.toPath().startsWith(root.toPath()) || !export.isFile) return false
    accept(export)
    return true
}

internal fun withCitySearchPreview(
    project: Project,
    source: VirtualFile,
    accept: (JsonFile) -> Unit,
) {
    if (!source.isInLocalFileSystem) return
    val base = project.basePath ?: return
    withCitySearchPreviewPath(File(base), File(source.path)) { path ->
        val virtual = LocalFileSystem.getInstance().findFileByIoFile(path) ?: return@withCitySearchPreviewPath
        val file = PsiManager.getInstance(project).findFile(virtual) as? JsonFile ?: return@withCitySearchPreviewPath
        withCitySearchExport(file, accept)
    }
}

internal fun withCitySearchExport(
    file: JsonFile,
    accept: (JsonFile) -> Unit,
): Boolean {
    var matched = false
    ActronModel.withRoot(file) { root ->
        ActronModel.text(root, "definition") { definition ->
            ActronModel.text(root, "version") { version ->
                if (definition == "city-search" && version == "19") {
                    matched = true
                    accept(file)
                }
            }
        }
    }
    return matched
}
