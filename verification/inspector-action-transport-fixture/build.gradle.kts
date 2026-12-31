import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    base
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

val revision = providers.gradleProperty("fixture.revision").get()
val sourceRoot = File(providers.gradleProperty("fixture.sourceRoot").get()).canonicalFile
val guardJar = File(providers.gradleProperty("fixture.guardJar").get()).canonicalFile
val actionMode = providers.gradleProperty("fixture.actions").orElse("off").get() == "on"
val negative = providers.gradleProperty("fixture.negative").orElse("off").get() == "on"
val verifyGeneratedSources =
    tasks.register<Exec>("verifyGeneratedSources") {
        val arguments = mutableListOf("python3", file("materialize_runtime.py").absolutePath, "--revision", revision, "--verify", sourceRoot.absolutePath)
        if (negative) arguments += "--negative"
        if (actionMode) arguments += "--actions"
        commandLine(arguments)
    }

val guard =
    configurations.create("sourceGuard") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
dependencies {
    add(guard.name, files(guardJar))
    add(guard.name, "org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}")
    add(guard.name, "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    add(guard.name, libs.serialization.json)
}
val checkGeneratedSyntax =
    tasks.register<JavaExec>("checkGeneratedSyntax") {
        dependsOn(verifyGeneratedSources)
        classpath(guard)
        mainClass.set("actron.verification.NullabilityGuard")
        args("--check", "--root", sourceRoot.absolutePath)
    }

subprojects {
    tasks.withType<KotlinCompilationTask<*>>().configureEach {
        dependsOn(checkGeneratedSyntax)
        inputs.file(guardJar)
        inputs.file(provider { sourceRoot.resolve(".actron/nullability/strict") })
        compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${guardJar.absolutePath}",
            "-P",
            "plugin:actron-nullability:root=${sourceRoot.absolutePath}",
            "-P",
            "plugin:actron-nullability:enforce=true",
        )
    }
}
