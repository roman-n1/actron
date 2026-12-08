plugins { java }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val serializationCompiler = configurations.create("serializationCompiler")

dependencies {
    serializationCompiler("org.jetbrains.kotlin:kotlin-serialization-compiler-plugin-embeddable:${libs.versions.kotlin.get()}")
    implementation(libs.serialization.json)
    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}")
}

val checkerClasspath = sourceSets.main.get().runtimeClasspath

val selfTest =
    tasks.register<JavaExec>("selfTest") {
        dependsOn(tasks.classes)
        classpath = checkerClasspath
        mainClass.set("actron.verification.NullabilityGuard")
        args("--self-test")
    }

val compilerTest =
    tasks.register<JavaExec>("compilerTest") {
        dependsOn(tasks.jar)
        classpath = checkerClasspath
        mainClass.set("actron.verification.CompilerGuardTest")
        args(
            tasks.jar
                .flatMap { it.archiveFile }
                .get()
                .asFile.absolutePath,
            serializationCompiler.singleFile.absolutePath,
        )
    }

tasks.register<JavaExec>("checkPolicy") {
    group = "verification"
    dependsOn(selfTest, compilerTest)
    classpath = checkerClasspath
    mainClass.set("actron.verification.NullabilityGuard")
    workingDir(rootProject.layout.projectDirectory)
    args("--check")
    providers.gradleProperty("actron.nullability.base").orNull?.let { args("--base-ref", it) }
}

tasks.register<JavaExec>("reportDebt") {
    group = "verification"
    description = "Reports current findings without changing or approving the baseline."
    dependsOn(selfTest)
    classpath = checkerClasspath
    mainClass.set("actron.verification.NullabilityGuard")
    workingDir(rootProject.layout.projectDirectory)
    args("--report")
}

tasks.register<JavaExec>("pruneBaseline") {
    group = "verification"
    description = "Removes resolved debt only; cannot add exceptions to the baseline."
    dependsOn(selfTest)
    classpath = checkerClasspath
    mainClass.set("actron.verification.NullabilityGuard")
    workingDir(rootProject.layout.projectDirectory)
    args("--prune")
}

tasks.register<JavaExec>("finishMigration") {
    group = "verification"
    description = "Enables strict policy only after every remaining violation is removed."
    dependsOn(selfTest, compilerTest)
    classpath = checkerClasspath
    mainClass.set("actron.verification.NullabilityGuard")
    workingDir(rootProject.layout.projectDirectory)
    args("--finish")
}

tasks.check { dependsOn(selfTest, compilerTest) }

val composeBooleanSelfTest =
    tasks.register<JavaExec>("composeBooleanSelfTest") {
        dependsOn(tasks.classes)
        classpath = checkerClasspath
        mainClass.set("actron.verification.ComposeBooleanGuard")
        args("--self-test")
    }

for ((taskName, mode) in mapOf("checkComposeNoBooleanLogic" to "--check", "reportComposeBooleanLogic" to "--report", "pruneComposeBooleanBaseline" to "--prune")) {
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        dependsOn(composeBooleanSelfTest)
        classpath = checkerClasspath
        mainClass.set("actron.verification.ComposeBooleanGuard")
        workingDir(rootProject.layout.projectDirectory)
        args(mode, providers.gradleProperty("actron.quality.base").getOrElse("HEAD"))
    }
}

tasks.check { dependsOn(composeBooleanSelfTest) }
