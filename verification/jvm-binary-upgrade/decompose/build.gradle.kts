import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins { kotlin("jvm") }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
val probeGroup = providers.gradleProperty("probe.group").get()
val probeVersion = providers.gradleProperty("probe.version").get()
val module = "actron-decompose-jvm"
dependencies { implementation("$probeGroup:$module:$probeVersion") }
val runtime = configurations.runtimeClasspath

tasks.register<JavaExec>("runFrozenConsumer") {
    val probeJar = providers.gradleProperty("probe.jar")
    val expectedDigest = providers.gradleProperty("probe.jarSha256")
    val java11 = providers.gradleProperty("probe.java11")
    val staging = providers.gradleProperty("probe.staging")
    val expectedDecompose = providers.gradleProperty("probe.decompose")
    val expectedEssenty = providers.gradleProperty("probe.essenty")
    mainClass.set("verification.FrozenDecomposeConsumerKt")
    setExecutable(java11.get())
    doFirst {
        val frozen = file(probeJar.get())
        val digest = sha256(frozen)
        check(digest == expectedDigest.get()) { "Frozen consumer bytes changed" }
        val artifacts =
            runtime
                .get()
                .incoming.artifacts.artifacts
        val external =
            artifacts.associate { artifact ->
                val id = artifact.id.componentIdentifier
                check(id is ModuleComponentIdentifier) { "Non-module runtime artifact: $id" }
                id to artifact.file
            }
        val actron = external.filterKeys { it.group == probeGroup }
        val expected = setOf("actron-statechart-jvm", "actron-decompose-jvm", "actron-persistence-jvm")
        check(actron.keys.map { it.module }.toSet() == expected && actron.size == expected.size)
        check(external.keys.filter { it.group == "com.arkivanov.essenty" }.all { it.version == expectedEssenty.get() })
        check(external.keys.none { it.group == "io.github.koma-kt" || it.module.startsWith("koma-") })
        check(external.keys.none { it.group == "co.touchlab" && it.module.startsWith("kermit") })
        val paths = mutableListOf<String>()
        for ((id, jar) in external.toSortedMap(compareBy({ it.group }, { it.module }, { it.version }))) {
            println("RUNTIME ${id.group}:${id.module}:${id.version} sha256=${sha256(jar)}")
        }
        for (artifactName in listOf("actron-statechart-jvm", "actron-decompose-jvm", "actron-persistence-jvm")) {
            val (id, jar) = actron.entries.single { it.key.module == artifactName }
            check(id.version == probeVersion)
            if (staging.isPresent) {
                check(!file("src").exists()) { "Candidate must not contain consumer source" }
                val staged = file("${staging.get()}/${probeGroup.replace('.', '/')}/${id.module}/${id.version}/${id.module}-${id.version}.jar")
                check(staged.isFile && jar.readBytes().contentEquals(staged.readBytes())) { "Resolved candidate bytes differ: $id" }
            }
            paths += jar.canonicalPath
        }

        fun artifact(
            group: String,
            name: String,
            version: String,
        ): File {
            val (id, jar) = external.entries.single { it.key.group == group && it.key.module == name }
            check(id.version == version) { "Unexpected runtime version: $id" }
            return jar
        }
        paths += artifact("com.arkivanov.decompose", "decompose-jvm", expectedDecompose.get()).canonicalPath
        for (name in listOf("lifecycle-jvm", "instance-keeper-jvm", "state-keeper-jvm", "back-handler-jvm")) {
            paths += artifact("com.arkivanov.essenty", name, expectedEssenty.get()).canonicalPath
        }
        classpath(files(frozen), runtime.get())
        args(listOf(digest) + paths)
        println("FROZEN consumer sha256=$digest")
    }
}
