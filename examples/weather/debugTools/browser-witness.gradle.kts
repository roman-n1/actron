import org.gradle.api.artifacts.VersionCatalogsExtension

// Explicit verification-only compiler and host; neither is an application dependency.
val kotlinVersion =
    extensions
        .getByType<VersionCatalogsExtension>()
        .named("libs")
        .findVersion("kotlin")
        .get()
        .requiredVersion
val browserWitnessCompiler = configurations.create("browserWitnessCompiler") { isCanBeConsumed = false }
val browserWitnessStdlib =
    configurations.create("browserWitnessStdlib") {
        isCanBeConsumed = false
        isTransitive = false
    }
dependencies.add(browserWitnessCompiler.name, "org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlinVersion")
dependencies.add(browserWitnessStdlib.name, "org.jetbrains.kotlin:kotlin-stdlib-js:$kotlinVersion@klib")

val packetSource = layout.projectDirectory.file("src/observationWire/kotlin/actron/example/weather/app/debug/OfflineObservationWire.kt")
val controlSource = rootProject.layout.projectDirectory.file("verification/inspector-read-session/src/commonTest/kotlin/actron/developer/session/ReadSessionControl.kt")
val viewerSource = layout.projectDirectory.file("src/browserWitness/kotlin/actron/example/weather/app/debug/ViewerControlProbe.kt")
val klibDirectory = layout.buildDirectory.dir("browser-observation-witness/klib")
val viewerDirectory = layout.buildDirectory.dir("browser-observation-witness/js")
val compilerMain = "org.jetbrains.kotlin.cli.js.K2JSCompiler"
val nullabilityPlugin = rootProject.layout.projectDirectory.file("verification/nullability-guard/build/libs/nullability-guard.jar")
val nullabilityStrictMarker = rootProject.layout.projectDirectory.file(".actron/nullability/strict")

val compileBrowserObservationViewerKlib =
    tasks.register<JavaExec>("compileBrowserObservationViewerKlib") {
        group = "verification"
        description = "Compile the real common observation wire for the isolated browser witness"
        dependsOn(":nullability-guard:jar")
        classpath(browserWitnessCompiler)
        mainClass.set(compilerMain)
        maxHeapSize = "1g"
        inputs.files(packetSource, controlSource, viewerSource, browserWitnessStdlib, nullabilityPlugin, nullabilityStrictMarker)
        outputs.dir(klibDirectory)
        notCompatibleWithConfigurationCache("Verification-only Kotlin/JS compiler inputs")
        doFirst {
            args(
                "-Xir-produce-klib-file",
                "-Xplugin=" + nullabilityPlugin.asFile.absolutePath,
                "-P",
                "plugin:actron-nullability:root=" + rootProject.projectDir.absolutePath,
                "-P",
                "plugin:actron-nullability:enforce=true",
                "-ir-output-dir",
                klibDirectory.get().asFile.absolutePath,
                "-ir-output-name",
                "viewer",
                "-libraries",
                browserWitnessStdlib.singleFile.absolutePath,
                packetSource.asFile.absolutePath,
                controlSource.asFile.absolutePath,
                viewerSource.asFile.absolutePath,
            )
        }
    }

val compileBrowserObservationViewer =
    tasks.register<JavaExec>("compileBrowserObservationViewer") {
        group = "verification"
        description = "Link the browser witness using the common Kotlin wire, not a duplicate JS codec"
        dependsOn(compileBrowserObservationViewerKlib)
        classpath(browserWitnessCompiler)
        mainClass.set(compilerMain)
        maxHeapSize = "1g"
        inputs.files(klibDirectory, browserWitnessStdlib)
        outputs.dir(viewerDirectory)
        notCompatibleWithConfigurationCache("Verification-only Kotlin/JS compiler inputs")
        doFirst {
            args(
                "-Xir-produce-js",
                "-Xinclude=" +
                    klibDirectory
                        .get()
                        .file("viewer.klib")
                        .asFile.absolutePath,
                "-ir-output-dir",
                viewerDirectory.get().asFile.absolutePath,
                "-ir-output-name",
                "viewer",
                "-libraries",
                browserWitnessStdlib.singleFile.absolutePath,
                "-module-kind",
                "plain",
            )
        }
    }

tasks.register<Exec>("verifyWeatherBrowserObservation") {
    group = "verification"
    description = "Exercise a real synthetic Weather Store through the protected local WSS browser witness"
    dependsOn("jvmTestClasses", compileBrowserObservationViewer)
    notCompatibleWithConfigurationCache("Developer-only test runtime and browser executable")
    val python = providers.gradleProperty("actronBrowserWitnessPython").orElse("python3")
    val chromium = providers.gradleProperty("actronBrowserWitnessChromium").orElse("/usr/bin/google-chrome")
    val jvmTests = tasks.named<Test>("jvmTest")
    doFirst {
        val java =
            file(System.getProperty("java.home"))
                .resolve("bin")
                .resolve(if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        commandLine(
            python.get(),
            layout.projectDirectory
                .file("browserWitness/browser_observation_witness.py")
                .asFile.absolutePath,
            "--html",
            layout.projectDirectory
                .file("browserWitness/browser.html")
                .asFile.absolutePath,
            "--viewer",
            viewerDirectory
                .get()
                .file("viewer.js")
                .asFile.absolutePath,
            "--chromium",
            chromium.get(),
            "--screenshot",
            layout.buildDirectory
                .file("browser-observation-witness/actual-weather-browser.png")
                .get()
                .asFile.absolutePath,
            "--",
            java.absolutePath,
            "-cp",
            jvmTests.get().classpath.asPath,
            "actron.example.weather.app.debug.WeatherBrowserControlFixture",
        )
    }
}
