import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins { alias(libs.plugins.kotlin.jvm) }

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

val normal = File(providers.gradleProperty("fixture.normalRuntimeJar").get()).canonicalFile
val debug = File(providers.gradleProperty("fixture.debugRuntimeJar").get()).canonicalFile
val guard = File(providers.gradleProperty("fixture.guardJar").get()).canonicalFile
val checkout = rootDir.resolve("../../..").canonicalFile

kotlin { compilerOptions.jvmTarget = JvmTarget.JVM_11 }

dependencies {
    implementation(files(normal))
    implementation(libs.coroutines.core)
}

tasks.withType<KotlinCompilationTask<*>>().configureEach {
    inputs.file(guard)
    compilerOptions.freeCompilerArgs.addAll(
        "-Xplugin=${guard.absolutePath}",
        "-P",
        "plugin:actron-nullability:root=${checkout.absolutePath}",
        "-P",
        "plugin:actron-nullability:enforce=true",
    )
}

val runtimeClasspath = configurations.named("runtimeClasspath")
val hostJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }

tasks.register<Exec>("verifyOrdinaryConsumer") {
    group = "verification"
    dependsOn(tasks.named("jar"))
    val java = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    doFirst {
        check(rootProject.allprojects.size == 1)
        check(tasks.names.none { it.startsWith("publish") || it.contains("MavenCentral") })
        val classpath = runtimeClasspath.get().files.map { it.canonicalFile }
        check(classpath.count { it == normal } == 1 && debug !in classpath)
        commandLine(
            listOf(
                "python3",
                rootDir.resolve("../verify_ordinary.py").canonicalPath,
                "--normal",
                normal.absolutePath,
                "--debug",
                debug.absolutePath,
                "--host",
                hostJar.get().asFile.absolutePath,
                "--java",
                java
                    .get()
                    .executablePath.asFile.absolutePath,
                "--classpath",
            ) + classpath.map { it.absolutePath },
        )
    }
}
