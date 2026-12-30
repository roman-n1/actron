import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins { alias(libs.plugins.kotlinMultiplatform) }
kotlin {
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }
    sourceSets.jvmMain.dependencies {
        implementation(project(":actron-test"))
        implementation(libs.serialization.json)
    }
}
val runtime = configurations.named("jvmRuntimeClasspath")
val jar = tasks.named("jvmJar")
val outputDir = layout.buildDirectory.dir("behaviour-review")
tasks.register<JavaExec>("exportBehaviour") {
    group = "verification"
    dependsOn(jar)
    classpath(runtime, jar)
    mainClass.set("actron.review.ReviewKt")
    val directory = outputDir.get().asFile
    outputs.dir(directory)
    workingDir(rootProject.layout.projectDirectory)
    val baseline = rootProject.file(providers.gradleProperty("actron.behaviour.baseline").getOrElse(".actron/baselines/submission.actron.json"))
    inputs.files(provider { if (baseline.isFile) listOf(baseline) else emptyList() })
    val fixtureSource = layout.projectDirectory.file("src/jvmMain/kotlin/actron/review/Review.kt")
    inputs.file(fixtureSource)
    args(directory.absolutePath, baseline.absolutePath, fixtureSource.asFile.relativeTo(rootProject.projectDir).invariantSeparatorsPath)
}

tasks.register<JavaExec>("exportSearchObservations") {
    group = "verification"
    dependsOn(jar)
    classpath(runtime, jar)
    mainClass.set("actron.review.SearchObservationExport")
    val output = layout.buildDirectory.file("search-observation-export/search-observations.tsv")
    outputs.file(output)
    args(output.get().asFile.absolutePath)
}

// Checkout-only local operator entry; not a runtime artifact or new model decoder.
tasks.register<JavaExec>("auditFiniteFixture") {
    group = "verification"
    dependsOn(jar)
    classpath(runtime, jar)
    mainClass.set("actron.review.FiniteAuditCli")
    val command = providers.gradleProperty("actron.audit.command").getOrElse("audit")
    args(command)
    if (command == "compare") {
        args(providers.gradleProperty("actron.audit.left").getOrElse("loading1"), providers.gradleProperty("actron.audit.right").getOrElse("loading2"))
    }
}

tasks.register<Exec>("verifyFiniteAuditCli") {
    group = "verification"
    dependsOn(jar)
    notCompatibleWithConfigurationCache("Checkout fixture runtime classpath is read at execution")
    doFirst {
        commandLine(
            "python3",
            rootProject.file("verification/behaviour-review/verify_finite_cli.py").absolutePath,
            "--java",
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "--classpath",
            files(runtime, jar).asPath,
        )
    }
}

// Gives local agents a direct JVM entry (stdout JSON and unmodified process exit code).
tasks.register("writeFiniteAuditClasspath") {
    group = "verification"
    dependsOn(jar)
    notCompatibleWithConfigurationCache("Checkout fixture runtime classpath is read at execution")
    val path = layout.buildDirectory.file("finite-audit/classpath.txt")
    inputs.files(runtime, jar)
    outputs.file(path)
    doLast {
        val file = path.get().asFile
        file.parentFile.mkdirs()
        file.writeText(files(runtime, jar).asPath)
    }
}
