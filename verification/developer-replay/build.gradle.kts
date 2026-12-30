import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Checkout-only developer toolkit. No publishing convention or production dependency.
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvm {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 11)
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    }
    sourceSets {
        named("jvmTest") {
            kotlin.srcDir(rootProject.file("verification/developer-replay/src/inspectorBridgeTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/metadataJvmTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/consumerJvmTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/consumerModel/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/commonTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/streamJvmTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/jvmTest/kotlin"))
        }
        jvmMain.dependencies {
            api(project(":actron-timetravel"))
            api(libs.serialization.json)
        }
        jvmTest.dependencies {
            implementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
            implementation(project(":actron-test"))
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
        }
    }
}

// Developer-only typed recording fixture; no host or MCP code enters jvmJar.
val syntheticReplayTest = tasks.named<Test>("jvmTest")
val syntheticBugRecording = layout.buildDirectory.file("synthetic-bug-replay/recording.json")
tasks.register<JavaExec>("exportSyntheticBugRecording") {
    group = "verification"
    description = "Export a synthetic typed recording from a real Store and virtual clock"
    dependsOn("jvmTestClasses")
    classpath(syntheticReplayTest.map { it.classpath })
    mainClass.set("actron.developer.replay.AgentBugRecordingJvmTest")
    outputs.file(syntheticBugRecording)
    args("export", syntheticBugRecording.get().asFile.absolutePath)
    doFirst {
        syntheticBugRecording
            .get()
            .asFile.parentFile
            .mkdirs()
    }
}

val syntheticHistoryRecording = layout.buildDirectory.file("synthetic-bug-replay/history.json")
tasks.register<JavaExec>("exportSyntheticHistoryRecording") {
    group = "verification"
    description = "Export view-only history with a known retained gap"
    dependsOn("jvmTestClasses")
    classpath(syntheticReplayTest.map { it.classpath })
    mainClass.set("actron.developer.replay.AgentBugRecordingJvmTest")
    outputs.file(syntheticHistoryRecording)
    args("export-display", syntheticHistoryRecording.get().asFile.absolutePath)
    doFirst {
        syntheticHistoryRecording
            .get()
            .asFile.parentFile
            .mkdirs()
    }
}

tasks.register<Exec>("verifySyntheticBugMcp") {
    group = "verification"
    description = "Verify actual typed import, replay, and source export through the independent official MCP client"
    dependsOn("exportSyntheticBugRecording", "exportSyntheticHistoryRecording", ":weather:debugTools:exportMcpCausalDecisionFixture")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val python = providers.gradleProperty("actronBugMcpPython").orElse("python3")
    val generated = layout.buildDirectory.file("synthetic-bug-replay/GeneratedSyntheticBugRegressionTest.kt")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-bug-replay-mcp/verify.py").absolutePath,
            "--classpath",
            syntheticReplayTest.get().classpath.asPath,
            "--host-main",
            "actron.developer.replay.SyntheticReplayHost",
            "--artifact",
            syntheticBugRecording.get().asFile.absolutePath,
            "--source",
            generated.get().asFile.absolutePath,
            "--view-artifact",
            syntheticHistoryRecording.get().asFile.absolutePath,
            "--causal-fixture",
            rootProject.file("examples/weather/debugTools/build/weather-mcp-fixture/causal.json").absolutePath,
        )
    }
}

// Resolve the pinned Kotlin version, not an installed compiler or a production dependency.
val syntheticReplayCompiler =
    configurations.create("syntheticReplayCompiler") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
dependencies.add(syntheticReplayCompiler.name, "org.jetbrains.kotlin:kotlin-compiler-embeddable:${libs.versions.kotlin.get()}")

tasks.register<Exec>("verifyGeneratedSyntheticBugRegression") {
    group = "verification"
    description = "Compile source returned by MCP, prove the corrected machine passes and the intended mutant fails"
    dependsOn("verifySyntheticBugMcp", ":nullability-guard:jar")
    // This opt-in fixture resolves the test runtime classpath from the JVM Test task at execution.
    notCompatibleWithConfigurationCache("Developer-only test runtime and compiler classpaths")
    val python = providers.gradleProperty("actronBugMcpPython").orElse("python3")
    val source = layout.buildDirectory.file("synthetic-bug-replay/GeneratedSyntheticBugRegressionTest.kt")
    val output = layout.buildDirectory.file("synthetic-bug-replay/generated-regression.jar")
    val guard = rootProject.layout.projectDirectory.file("verification/nullability-guard/build/libs/nullability-guard.jar")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-bug-replay-mcp/verify_generated.py").absolutePath,
            "--classpath",
            syntheticReplayTest.get().classpath.asPath,
            "--compiler-classpath",
            syntheticReplayCompiler.asPath,
            "--nullability-guard",
            guard.asFile.absolutePath,
            "--root",
            rootProject.projectDir.absolutePath,
            "--source",
            source.get().asFile.absolutePath,
            "--output",
            output.get().asFile.absolutePath,
        )
    }
}

// A separate JVM application with no Weather dependency; local owner stdin is isolated from MCP.
tasks.register<Exec>("verifyLocalInspectorConsumer") {
    group = "verification"
    description = "Run a separate opt-in JVM consumer against the official read-only MCP SDK"
    dependsOn("jvmTestClasses", "jvmJar")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val jar = tasks.named<Jar>("jvmJar")
    val python = providers.gradleProperty("actronWeatherMcpPython").orElse("python3")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-mcp/verify_consumer.py").absolutePath,
            "--checked-jar",
            jar
                .get()
                .archiveFile
                .get()
                .asFile.absolutePath,
            "--classpath",
            syntheticReplayTest.get().classpath.asPath,
            "--java",
            syntheticReplayTest
                .get()
                .javaLauncher
                .get()
                .executablePath.asFile.absolutePath,
        )
    }
}

// A separate actual JVM consumer and Python official SDK use the same selected TLS read session.
tasks.register<Exec>("verifyProtectedInspectorConsumer") {
    group = "verification"
    description = "Run separate opt-in JVM consumer against official read-only MCP SDK via mutual TLS loopback"
    dependsOn("jvmTestClasses", "jvmJar")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val jar = tasks.named<Jar>("jvmJar")
    val python = providers.gradleProperty("actronWeatherMcpPython").orElse("python3")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-mcp/verify_protected_consumer.py").absolutePath,
            "--checked-jar",
            jar
                .get()
                .archiveFile
                .get()
                .asFile.absolutePath,
            "--classpath",
            syntheticReplayTest.get().classpath.asPath,
            "--java",
            syntheticReplayTest
                .get()
                .javaLauncher
                .get()
                .executablePath.asFile.absolutePath,
        )
    }
}
