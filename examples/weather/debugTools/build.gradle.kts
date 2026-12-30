import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

plugins {
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.compose.compiler)
}

val iosLiveObservationWitness = providers.gradleProperty("actronIosLiveObservationWitness").map { it == "on" }.orElse(false)

kotlin {
    android {
        // Compose Resources must be packaged as Android assets for this KMP target.
        androidResources.enable = true
        namespace = "actron.example.weather.debug"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        withHostTest {}
        compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            export(project.dependencyFactory.createProjectDependency(":weather:shared"))
            transitiveExport = true
            isStatic = true
        }
    }
    jvm()
    js {
        binaries.executable()
        browser()
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        binaries.executable()
        browser()
    }
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.resources)
            api(project(":weather:shared"))
            implementation(project(":actron-timetravel-compose"))
            implementation(libs.decompose.core)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.coroutines.core)
            implementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
            implementation(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(project(":actron-test"))
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation("io.ktor:ktor-client-mock:3.5.0")
        }
        jvmMain.dependencies {
            implementation("io.ktor:ktor-client-cio:3.5.0")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("io.ktor:ktor-client-okhttp:3.5.0")
        }
        jsMain.dependencies {
            implementation("io.ktor:ktor-client-js:3.5.0")
        }
        wasmJsMain.dependencies {
            implementation("io.ktor:ktor-client-js:3.5.0")
        }
        iosMain.dependencies {
            implementation("io.ktor:ktor-client-darwin:3.5.0")
        }
        named("commonTest") {
            kotlin.srcDir("src/observationWire/kotlin")
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/commonTest/kotlin"))
        }
        named("jvmTest") {
            kotlin.srcDir("src/observationDemoJvmTest/kotlin")
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/streamJvmTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/jvmTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/developer-replay/src/inspectorBridgeTest/kotlin"))
            kotlin.srcDir(rootProject.file("verification/inspector-read-session/src/metadataJvmTest/kotlin"))
        }
        if (iosLiveObservationWitness.get()) {
            named("iosSimulatorArm64Test") {
                kotlin.srcDir("src/iosLiveObservationTest/kotlin")
                dependencies { implementation("io.ktor:ktor-client-websockets:3.5.0") }
            }
        }
        jvmTest.dependencies {
            implementation(project(":developer-replay"))
            implementation(compose.desktop.currentOs)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
            implementation(libs.compose.uiTest)
        }
    }
}

compose.resources {
    packageOfResClass = "actron.example.weather.debug.resources"
}

// Assertions use a reproducible baseline; locale integration tests override and restore it.
tasks.withType<Test>().configureEach {
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
}

val simulationRuntime = configurations.named("jvmRuntimeClasspath")
val simulationJar = tasks.named("jvmJar")
tasks.register<JavaExec>("simulateCitySearch") {
    group = "application"
    description = "Run the offline Weather City Search simulator"
    dependsOn(simulationJar)
    classpath(simulationRuntime, simulationJar)
    mainClass.set("actron.example.weather.app.debug.CitySearchSimulationCliKt")
    standardInput = System.`in`
}

// The OS-specific receiver and its launcher are in jvmTest, never jvmJar.
val usbInspectorTestClasses = tasks.named<Test>("jvmTest")
tasks.register<JavaExec>("runUsbWeatherInspector") {
    group = "application"
    description = "Open the separate developer-only Weather USB Inspector window"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.DeveloperWeatherInspectorKt")
}

tasks.register<JavaExec>("runOfflineWeatherInspector") {
    group = "application"
    description = "Open a local read-only Weather Inspector demo with synthetic data"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.OfflineWeatherDemoInspector")
}

tasks.register<JavaExec>("runProtectedOfflineWeatherInspector") {
    group = "application"
    description = "Open the separate protected loopback demo with synthetic data"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.ProtectedOfflineWeatherDemoInspector")
}

val weatherDebugJar = tasks.named<Jar>("jvmJar")
usbInspectorTestClasses.configure {
    dependsOn(weatherDebugJar)
    inputs.file(weatherDebugJar.flatMap { it.archiveFile })
    systemProperty(
        "actron.weather.debugJar",
        weatherDebugJar
            .flatMap { it.archiveFile }
            .get()
            .asFile.absolutePath,
    )
}

val citySearchPreviewSource =
    project(":weather:shared").layout.projectDirectory.file(
        "src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt",
    )
usbInspectorTestClasses.configure {
    inputs.file(citySearchPreviewSource)
    systemProperty("actron.weather.citySearchSource", citySearchPreviewSource.asFile.absolutePath)
}
tasks.register<JavaExec>("exportCitySearchPreview") {
    group = "verification"
    description = "Export a read-only graph for the actual City Search machine and its two parallel Error transitions"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.CitySearchPreviewExport")
    val output = layout.buildDirectory.dir("city-search-preview")
    inputs.file(citySearchPreviewSource)
    val mode = providers.gradleProperty("actronCitySearchPreview").orElse("graph")
    inputs.property("previewMode", mode)
    outputs.dir(output)
    args(rootProject.layout.projectDirectory.asFile.absolutePath, output.get().asFile.absolutePath, mode.get())
}

tasks.register<JavaExec>("exportWeatherMcpFixture") {
    group = "verification"
    description = "Export a closed synthetic Inspector display receipt for the developer-only MCP reader"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.WeatherMcpFixtureExport")
    val receipt = layout.buildDirectory.file("weather-mcp-fixture/receipt.json")
    outputs.file(receipt)
    args(receipt.get().asFile.absolutePath)
}

tasks.register<JavaExec>("verifyWeatherLiveMcpFixture") {
    group = "verification"
    description = "Run the protected synthetic Store and independent MCP client on the local developer host"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.WeatherLiveMcpFixture")
    val python = providers.gradleProperty("actronWeatherMcpPython").orElse("python3")
    args(python.get(), rootProject.file("tooling/actron-mcp/verify_live.py").absolutePath)
}

tasks.register<JavaExec>("verifyMetadataGroupMcpFixture") {
    group = "verification"
    description = "Run two non-Weather Stores and an independent MCP client on the local developer host"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.MetadataGroupMcpFixture")
    val python = providers.gradleProperty("actronWeatherMcpPython").orElse("python3")
    args(python.get(), rootProject.file("tooling/actron-mcp/verify_metadata_group.py").absolutePath)
}

tasks.register<JavaExec>("exportMcpCausalDecisionFixture") {
    group = "verification"
    description = "Export bounded causal metadata from an actual synthetic statechart decision sequence"
    dependsOn("jvmTestClasses")
    classpath(usbInspectorTestClasses.map { it.classpath })
    mainClass.set("actron.example.weather.app.debug.McpCausalDecisionFixture")
    val receipt = layout.buildDirectory.file("weather-mcp-fixture/causal.json")
    outputs.file(receipt)
    args(receipt.get().asFile.absolutePath)
}

val currentWeatherReplayArtifact = layout.buildDirectory.file("weather-mcp-fixture/current-weather-replay.json")
val exportCurrentWeatherReplay =
    tasks.register<JavaExec>("exportCurrentWeatherReplay") {
        group = "verification"
        description = "Export actual CurrentWeather typed Store recording from the developer test host"
        dependsOn("jvmTestClasses")
        classpath(usbInspectorTestClasses.map { it.classpath })
        mainClass.set("actron.example.weather.app.debug.WeatherDeveloperReplayExport")
        outputs.file(currentWeatherReplayArtifact)
        args(currentWeatherReplayArtifact.get().asFile.absolutePath)
        doFirst {
            currentWeatherReplayArtifact
                .get()
                .asFile.parentFile
                .mkdirs()
        }
    }

tasks.register<Exec>("verifyCurrentWeatherReplayMcp") {
    group = "verification"
    description = "Verify real app-owned definition with the opt-in developer replay toolkit through MCP"
    dependsOn("exportCurrentWeatherReplay")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val python = providers.gradleProperty("actronBugMcpPython").orElse("python3")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-mcp/verify_weather_replay.py").absolutePath,
            "--classpath",
            usbInspectorTestClasses.get().classpath.asPath,
            "--artifact",
            currentWeatherReplayArtifact.get().asFile.absolutePath,
            "--java-executable",
            exportCurrentWeatherReplay
                .get()
                .javaLauncher
                .get()
                .executablePath.asFile.absolutePath,
        )
    }
}

tasks.register("writeCurrentWeatherReplayHostClasspath") {
    group = "verification"
    description = "Write the developer-only JVM host classpath for explicit local MCP configuration"
    dependsOn("jvmTestClasses")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val output = layout.buildDirectory.file("weather-mcp-fixture/current-weather-host-classpath.txt")
    outputs.file(output)
    doLast {
        val file = output.get().asFile
        file.parentFile.mkdirs()
        file.writeText(usbInspectorTestClasses.get().classpath.asPath)
    }
}

val qaTypedExportReceipt = layout.buildDirectory.file("weather-mcp-fixture/qa-selected-typed-recording.json")
val qaTypedExportUiTest =
    tasks.register<Test>("qaTypedExportUiTest") {
        group = "verification"
        description = "Click the desktop QA opt-in/preview/confirm flow and retain its exact chosen synthetic file"
        dependsOn("jvmTestClasses")
        notCompatibleWithConfigurationCache("Developer-only UI test runtime")
        testClassesDirs = usbInspectorTestClasses.get().testClassesDirs
        classpath = usbInspectorTestClasses.get().classpath
        useJUnit()
        filter { includeTestsMatching("actron.example.weather.app.debug.OfflineWeatherTypedExportUiTest") }
        systemProperty("actron.weather.qaTypedExportReceipt", qaTypedExportReceipt.get().asFile.absolutePath)
        outputs.file(qaTypedExportReceipt)
        outputs.upToDateWhen { false }
        doFirst {
            val file = qaTypedExportReceipt.get().asFile
            file.parentFile.mkdirs()
            file.delete()
        }
    }

tasks.register<Exec>("verifyQaTypedExportMcp") {
    group = "verification"
    description = "Verify the exact UI-selected typed recording through the app-owned MCP host"
    dependsOn("qaTypedExportUiTest")
    notCompatibleWithConfigurationCache("Developer-only test runtime classpath")
    val python = providers.gradleProperty("actronBugMcpPython").orElse("python3")
    doFirst {
        commandLine(
            python.get(),
            rootProject.file("tooling/actron-mcp/verify_qa_typed_export.py").absolutePath,
            "--classpath",
            usbInspectorTestClasses.get().classpath.asPath,
            "--artifact",
            qaTypedExportReceipt.get().asFile.absolutePath,
            "--java-executable",
            qaTypedExportUiTest
                .get()
                .javaLauncher
                .get()
                .executablePath.asFile.absolutePath,
        )
    }
}

// Explicit browser observation verification; no production WebSocket listener.
apply(from = "browser-witness.gradle.kts")

// The reverse WSS witness runs only in the explicitly provisioned test simulator.
if (iosLiveObservationWitness.get()) {
    tasks.withType<KotlinNativeSimulatorTest>().configureEach {
        if (name == "iosSimulatorArm64Test") {
            val ownedId = providers.environmentVariable("ACTRON_IOS_OBSERVATION_SIMULATOR").get()
            require(ownedId.matches(Regex("[0-9A-Fa-f-]{36}")))
            device.set(ownedId)
            device.disallowChanges()
            standalone.set(false)
            standalone.disallowChanges()
            environment("SIMCTL_CHILD_ACTRON_IOS_OBSERVATION_PORT", providers.environmentVariable("ACTRON_IOS_OBSERVATION_PORT").get(), tracked = false)
            environment("SIMCTL_CHILD_ACTRON_IOS_OBSERVATION_UNTRUSTED_PORT", providers.environmentVariable("ACTRON_IOS_OBSERVATION_UNTRUSTED_PORT").get(), tracked = false)
            environment("SIMCTL_CHILD_ACTRON_IOS_OBSERVATION_PROTOCOL", providers.environmentVariable("ACTRON_IOS_OBSERVATION_PROTOCOL").get(), tracked = false)
            filter.includeTestsMatching("actron.example.weather.app.debug.IosReverseObservationWitnessTest")
            outputs.upToDateWhen { false }
            outputs.cacheIf { false }
        }
    }
}
