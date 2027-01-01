import org.gradle.api.tasks.testing.AbstractTestTask

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

val groupId = providers.gradleProperty("consumer.group").get()
val artifactVersion = providers.gradleProperty("consumer.version").get()
val modules = providers.gradleProperty("consumer.modules").get().split(',')

kotlin {
    when (val target = providers.gradleProperty("consumer.target").get()) {
        "iosX64" -> {
            iosX64()
        }

        "macosArm64" -> {
            macosArm64()
        }

        "linuxX64" -> {
            linuxX64()
        }

        "linuxArm64" -> {
            linuxArm64()
        }

        "mingwX64" -> {
            mingwX64()
        }

        "tvosArm64" -> {
            tvosArm64()
        }

        "tvosSimulatorArm64" -> {
            tvosSimulatorArm64()
        }

        "watchosArm64" -> {
            watchosArm64()
        }

        "watchosDeviceArm64" -> {
            watchosDeviceArm64()
        }

        "watchosSimulatorArm64" -> {
            watchosSimulatorArm64()
        }

        "wasmWasi" -> {
            @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
            wasmWasi { nodejs() }
        }

        else -> {
            error("Unknown headless consumer target: $target")
        }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir(providers.gradleProperty("consumer.contractSources").get())
        }
        commonMain.dependencies {
            for (module in modules) {
                implementation("$groupId:$module:$artifactVersion")
            }
        }
        if ("actron-decompose" in modules) {
            commonTest {
                kotlin.srcDir("src/decomposeTest/kotlin")
            }
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

// An isolated directory proves this invocation actually ran rather than reusing a stale report.
providers.gradleProperty("consumer.headlessTestResults").orNull?.let { resultRoot ->
    tasks.withType<AbstractTestTask>().configureEach {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("CI requires actual consumer execution") { true }
        reports.junitXml.outputLocation.set(file("$resultRoot/$name"))
    }
}
