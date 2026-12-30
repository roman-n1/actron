import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import java.security.MessageDigest

plugins {
    id("org.jetbrains.kotlin.multiplatform") apply false
    id("com.android.kotlin.multiplatform.library") apply false
    id("org.jetbrains.compose") apply false
    id("org.jetbrains.kotlin.plugin.compose") apply false
}

val forkGroup = providers.gradleProperty("consumer.group").get()
val forkVersion = providers.gradleProperty("consumer.version").get()
val target = providers.gradleProperty("consumer.target").get()
val includeTelemetry =
    providers
        .gradleProperty("consumer.includeTelemetry")
        .map(String::toBooleanStrict)
        .orElse(true)
        .get()

// Resolve real published variants. POM/metadata checks alone cannot detect accidental source
// substitution, missing transitive dependencies or debug tooling entering a release graph.
tasks.register("verifyPublishedGraphs") {
    group = "verification"
    doLast {
        val suffix = mapOf("jvm" to "jvm", "android" to "android", "js" to "js", "wasm" to "wasm-js", "ios" to "iossimulatorarm64").getValue(target)
        val productionNames = mutableSetOf("actron-decompose", "actron-statechart", "actron-compose", "actron-persistence")
        if (includeTelemetry && (target == "jvm" || target == "android")) {
            productionNames += "actron-diagnostics-sdk"
        }
        if (includeTelemetry && target == "android") {
            productionNames += "actron-diagnostics-crashlytics"
        }
        val allNames = productionNames + setOf("actron-test", "actron-timetravel", "actron-timetravel-compose")

        val compileConfiguration = mapOf("jvm" to "jvmCompileClasspath", "android" to "androidCompileClasspath", "js" to "jsCompileClasspath", "wasm" to "wasmJsCompileClasspath", "ios" to "iosSimulatorArm64CompileKlibraries").getValue(target)

        fun modules(
            projectName: String,
            configurationName: String,
        ): Set<String> {
            val configuration = project(projectName).configurations.getByName(configurationName)
            val components =
                configuration.incoming.resolutionResult.allComponents
                    .map { it.id }
            check(components.none { it is ProjectComponentIdentifier && it.projectPath != projectName }) { "Source project substitution in $projectName" }
            val externalModules = components.filterIsInstance<ModuleComponentIdentifier>()
            val upstream =
                externalModules.filter {
                    it.group == "io.github.koma-kt" || it.module.startsWith("koma-")
                }
            check(upstream.isEmpty()) { "Unsupported upstream Koma dependencies in $projectName: $upstream" }
            check(externalModules.none { it.group == "co.touchlab" && it.module.startsWith("kermit") }) { "Unexpected Kermit in $projectName" }
            check(externalModules.none { it.group.startsWith("io.modelcontextprotocol") || (it.group == "io.ktor" && it.module.startsWith("ktor-server")) }) { "Remote developer transport in $projectName/$configurationName" }
            if (!includeTelemetry && projectName == ":app") {
                check(externalModules.none { it.group.startsWith("io.opentelemetry") || it.group.startsWith("io.sentry") || it.group.startsWith("com.google.firebase") }) { "Optional telemetry in strict release consumer: $configurationName" }
            }
            val actron = externalModules.filter { it.group == forkGroup }
            check(actron.all { it.version == forkVersion }) { "Wrong fork version in $projectName: $actron" }
            return actron.filter { it.module != "actron-bom" }.map { it.module.removeSuffix("-$suffix") }.toSet()
        }
        val production = modules(":app", compileConfiguration)
        check(production == productionNames) { "Published production graph: $production; expected $productionNames" }
        val tooling = modules(":tooling", compileConfiguration)
        check(tooling + production == allNames) { "Some published modules are unconsumed: ${allNames - tooling - production}" }
        if (target == "jvm" || target == "android") {
            val runtimeName = if (target == "jvm") "jvmRuntimeClasspath" else "androidRuntimeClasspath"
            val runtime = modules(":app", runtimeName)
            check(runtime == productionNames) { "Published release runtime graph: $runtime; expected $productionNames" }
            logger.lifecycle("Published $target runtime graph verified: $runtime; telemetry=$includeTelemetry")
        }
        if (target == "jvm") {
            val runtime = project(":app").configurations.getByName("jvmRuntimeClasspath")
            val components =
                runtime.incoming.resolutionResult.allComponents
                    .map { it.id }
            check(components.none { it is ProjectComponentIdentifier && it.projectPath != ":app" }) { "Source substitution in app JVM runtime" }
            val external = components.filterIsInstance<ModuleComponentIdentifier>()
            check(external.none { it.group == "io.github.koma-kt" || it.module.startsWith("koma-") })
            check(external.none { it.group == "co.touchlab" && it.module.startsWith("kermit") })
            val resolved =
                runtime.incoming.artifacts.artifacts.filter { artifact ->
                    val id = artifact.id.componentIdentifier
                    id is ModuleComponentIdentifier && id.group == forkGroup
                }
            val ids = resolved.map { it.id.componentIdentifier as ModuleComponentIdentifier }
            val expected = productionNames.map { "$it-jvm" }.toSet()
            check(ids.map { it.module }.toSet() == expected && ids.size == expected.size) {
                "Published production JVM runtime artifacts: $ids; expected $expected"
            }
            val stagedRepository = providers.gradleProperty("consumer.repository").get()
            for (artifact in resolved) {
                val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
                check(id.version == forkVersion) { "Unexpected runtime artifact: $id" }
                val path = "${forkGroup.replace('.', '/')}/${id.module}/${id.version}/${id.module}-${id.version}.jar"
                val staged = file("$stagedRepository/$path")
                val jar = artifact.file
                check(staged.isFile && jar.readBytes().contentEquals(staged.readBytes())) { "Resolved runtime bytes differ from staging: $id" }
                val digest = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
                logger.lifecycle("Published JVM production runtime $id sha256=$digest")
            }
        }
        logger.lifecycle("Published $target graphs verified: production=$production; tooling=$tooling")
    }
}

// External Maven consumption remains isolated; its authored Kotlin follows the same policy.
val actronRepository = rootProject.projectDir.parentFile.parentFile
val nullabilityPolicyJar = project(":nullability-policy").layout.buildDirectory.file("libs/nullability-policy.jar")
subprojects {
    if (name != "nullability-policy") {
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
            dependsOn(":nullability-policy:jar")
            inputs.files(nullabilityPolicyJar, actronRepository.resolve(".actron/nullability/strict"))
            compilerOptions.freeCompilerArgs.addAll(
                "-Xplugin=${nullabilityPolicyJar.get().asFile.absolutePath}",
                "-P",
                "plugin:actron-nullability:root=${actronRepository.absolutePath}",
            )
        }
    }
}
