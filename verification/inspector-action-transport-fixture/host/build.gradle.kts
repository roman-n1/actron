import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.kotlin.jvm) }

evaluationDependsOn(":runtime")

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

val sourceRoot = File(providers.gradleProperty("fixture.sourceRoot").get()).canonicalFile
val normalRuntime = File(providers.gradleProperty("fixture.normalRuntimeJar").get()).canonicalFile
val actionMode = providers.gradleProperty("fixture.actions").orElse("off").get() == "on"
kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    sourceSets.main { kotlin.setSrcDirs(listOf(sourceRoot.resolve("fixture-host/src/main/kotlin"))) }
}

dependencies { implementation(project(":runtime")) }

val runtimeClasspath = configurations.named("runtimeClasspath")
val packagedClasspath =
    runtimeClasspath
        .get()
        .incoming
        .artifactView {
            attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ArtifactTypeDefinition.JAR_TYPE)
        }.files
val runtimeJar = project(":runtime").tasks.named<Jar>("jvmJar").flatMap { it.archiveFile }
val hostJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
val verifyRuntimeGraph =
    tasks.register("verifyRuntimeGraph") {
        dependsOn(packagedClasspath)
        doLast {
            val standalone = rootProject.allprojects
            check(standalone.map { it.path }.toSet() == setOf(":", ":runtime", ":host"))
            check(standalone.none { it.pluginManager.hasPlugin("maven-publish") || it.pluginManager.hasPlugin("actron.publish") || it.pluginManager.hasPlugin("com.vanniktech.maven.publish") })
            check(standalone.flatMap { it.tasks.names }.none { it.startsWith("publish") || it.contains("MavenCentral") })
            val components =
                runtimeClasspath
                    .get()
                    .incoming.resolutionResult.allComponents
                    .map { it.id }
            val projects = components.filterIsInstance<ProjectComponentIdentifier>()
            check(projects.map { it.projectPath }.sorted() == listOf(":host", ":runtime")) { "Unexpected runtime projects: $projects" }
            val modules = components.filterIsInstance<ModuleComponentIdentifier>()
            check(modules.none { it.group == "io.github.roman-n1" || it.module.startsWith("actron-") }) { "Ordinary Actron module resolved: $modules" }
            check(packagedClasspath.files.count { it.canonicalFile == runtimeJar.get().asFile.canonicalFile } == 1) { "Expected exact packaged runtime once" }
            logger.lifecycle("Exactly three standalone projects, no publication tasks, one checkout runtime and no ordinary Actron module")
        }
    }

tasks.register<Exec>("verifyPackagedRuntime") {
    group = "verification"
    dependsOn(verifyRuntimeGraph, tasks.named("jar"), ":runtime:jvmJar")
    val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    doFirst {
        val actionArguments = if (actionMode) listOf("--actions", "--normal-sources", providers.gradleProperty("fixture.normalSourcesJar").get()) else emptyList()
        commandLine(
            listOf(
                "python3",
                rootProject.file("verify_artifacts.py").absolutePath,
                "--runtime",
                runtimeJar.get().asFile.absolutePath,
                "--normal",
                normalRuntime.absolutePath,
                "--host",
                hostJar.get().asFile.absolutePath,
                "--java",
                java
                    .get()
                    .executablePath.asFile.absolutePath,
            ) + actionArguments + listOf("--classpath") + packagedClasspath.files.map { it.absolutePath },
        )
    }
}

tasks.register<Exec>("verifyProtectedActionTransport") {
    group = "verification"
    dependsOn(verifyRuntimeGraph, tasks.named("jar"), ":runtime:jvmJar")
    val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    doFirst {
        check(actionMode)
        commandLine(
            listOf(
                providers.gradleProperty("fixture.mcpPython").get(),
                rootProject.file("verify_transport.py").absolutePath,
                "--java",
                java
                    .get()
                    .executablePath.asFile.absolutePath,
                "--runtime",
                runtimeJar.get().asFile.absolutePath,
                "--classpath",
                hostJar.get().asFile.absolutePath,
            ) + packagedClasspath.files.map { it.absolutePath },
        )
    }
}
