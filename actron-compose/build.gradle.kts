import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.compose.compiler)
    // Generates serializers only for the test-owned Navigation 3 keys and screen data.
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.actron.publish)
}

group = "io.github.roman-n1"
version = libs.versions.actron.get()

kotlin {
    android {
        namespace = "actron.compose"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        androidResources.enable = true

        // withJava() // enable java compilation support
        withHostTestBuilder {}.configure {
            // Compose runtime calls android.os.Trace in the shared composition tests.
            isReturnDefaultValues = true
        }
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }

        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    iosArm64()
    iosSimulatorArm64()
    macosArm64()
    jvm {
        attributes.attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 11)
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    // Web targets (js / wasmJs) are browser-only here — intentionally no nodejs(). This module
    // depends on Compose Multiplatform, whose rendering layer (Skiko) ships a
    // browser-only web runtime: the generated skiko.mjs has its Node loader
    // compiled out, so running on Node aborts with
    // "both async and sync fetching of the wasm failed". The pure-logic modules
    // (actron-statechart etc.) have no Skiko dependency and therefore also add nodejs().
    // Compose 1.12 validates executable binaries so browser UI tests bundle Skiko with webpack.
    js {
        binaries.executable()
        browser()
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        binaries.executable()
        // Karma's browser timeouts are raised in karma.config.d/timeout.js so the
        // large Skiko/Compose Wasm test bundle has time to load on slower (CI)
        // machines before the no-activity watchdog fires.
        browser()
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":actron-statechart"))
            api(libs.compose.runtime)
            implementation(libs.rin)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
        }
        getByName("androidDeviceTest").dependencies {
            // Optional host witness, not a dependency of any published runtime variant.
            implementation(project(":actron-persistence"))
            implementation(libs.androidx.navigation3.runtime)
            implementation(libs.androidx.navigation3.ui)
            implementation(libs.androidx.navigation3.viewmodel)
            implementation(libs.androidx.navigation3.viewmodel.compose)
            implementation(libs.compose.foundation)
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("androidx.compose.ui:ui-test-junit4:1.11.0")
            implementation(libs.androidx.test.espresso)
            implementation("androidx.test:runner:1.7.0")
            implementation("androidx.test:rules:1.7.0")
            implementation("androidx.test.ext:junit:1.3.0")
        }
        jvmTest.dependencies {
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.lifecycle.runtime.compose)
        }
    }
}

// rin 0.4.0 pulls org.jetbrains.compose.ui:* transitively at 1.6.10, which never
// gets upgraded to the current plugin version because the ui artifacts are only
// runtime/transitive here. The 1.6.10 ui klibs ship an older androidx.collection
// representation that collides with the current one, so the JS/Wasm IR linker fails
// with "androidx.collection/EmptyFloatArray is already bound". Force the whole
// compose.ui group to the plugin version so a single collection klib is on the
// classpath.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.compose.ui") {
            useVersion(
                libs.versions.compose.multiplatform
                    .get(),
            )
        }
    }
}

publishConvention {
    artifactId.set("actron-compose")
}
