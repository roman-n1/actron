import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.actron.publish)
    alias(libs.plugins.kotlin.serialization)
}

group = "io.github.roman-n1"
version = libs.versions.actron.get()

kotlin {
    android {
        namespace = "actron.timetravel"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()

        // withJava() // enable java compilation support
        withHostTestBuilder {}.configure {}
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }

        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    iosArm64()
    iosSimulatorArm64()
    iosX64()
    macosArm64()
    linuxX64()
    linuxArm64()
    mingwX64()
    tvosArm64()
    tvosSimulatorArm64()
    watchosArm64()
    watchosDeviceArm64()
    watchosSimulatorArm64()
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmWasi {
        nodejs()
    }
    jvm {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 11)
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    js {
        browser()
        nodejs {
            testTask {
                useMocha { timeout = "300s" }
            }
        }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs {
            testTask {
                useMocha { timeout = "300s" }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":actron-persistence"))
            api(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(project(":actron-test"))
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
        }
    }
}

publishConvention {
    artifactId.set("actron-timetravel")
}

// ENOSPC is opt-in on a bounded CI mount; cached ordinary JVM results must not skip that mode.
tasks.withType<Test>().configureEach {
    inputs.property("actronEnospcDirectory", providers.environmentVariable("ACTRON_ENOSPC_DIRECTORY").orElse(""))
}

// Developer-only typed recording fixture; no host or MCP code enters jvmJar.
val syntheticReplayTest = tasks.named<Test>("jvmTest")
val syntheticBugRecording = layout.buildDirectory.file("synthetic-bug-replay/recording.json")
tasks.register<JavaExec>("exportSyntheticBugRecording") {
    group = "verification"
    description = "Export a synthetic typed recording from a real Store and virtual clock"
    dependsOn("jvmTestClasses")
    classpath(syntheticReplayTest.map { it.classpath })
    mainClass.set("actron.timetravel.AgentBugRecordingJvmTest")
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
    mainClass.set("actron.timetravel.AgentBugRecordingJvmTest")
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
