import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins { kotlin("jvm") }

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

val probeGroup = providers.gradleProperty("probe.group").get()
val probeVersion = providers.gradleProperty("probe.version").get()
val module = "actron-statechart-jvm"
dependencies { implementation("$probeGroup:$module:$probeVersion") }
val runtime = configurations.runtimeClasspath

// This task deliberately does not depend on any Kotlin compilation, classes, or jar task.
tasks.register<JavaExec>("runFrozenConsumer") {
    val probeJar = providers.gradleProperty("probe.jar")
    val expectedDigest = providers.gradleProperty("probe.jarSha256")
    val java11 = providers.gradleProperty("probe.java11")
    val candidateJar = providers.gradleProperty("probe.candidateJar")
    mainClass.set("verification.FrozenConsumerKt")
    setExecutable(java11.get())
    doFirst {
        val frozen = file(probeJar.get())
        val actualDigest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(frozen.readBytes())
                .joinToString("") { "%02x".format(it) }
        check(actualDigest == expectedDigest.get()) { "Frozen consumer bytes changed" }
        val actronJars =
            runtime.get().incoming.artifacts.artifacts.filter { artifact ->
                val id = artifact.id.componentIdentifier
                id is ModuleComponentIdentifier && id.group == probeGroup
            }
        check(actronJars.size == 1) { "Expected exactly one Actron runtime artifact: $actronJars" }
        val artifact = actronJars.single()
        val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
        val library = artifact.file
        check(id.module == module && id.version == probeVersion) { "Unexpected Actron artifact: $id" }
        if (candidateJar.isPresent) {
            check(library.readBytes().contentEquals(file(candidateJar.get()).readBytes())) {
                "Resolved candidate differs from the isolated publication"
            }
        }
        classpath(files(frozen), runtime.get())
        args(library.canonicalPath, actualDigest)
    }
}
