plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.composeMultiplatform)
}

// Only the isolated emulator check opts into debug signing or the plain release control.
val releaseVerification = providers.gradleProperty("actron.weather.verifyRelease").orElse("off").get()
require(releaseVerification in setOf("off", "plain", "minified")) { "Invalid Weather release verification mode: $releaseVerification" }

// This fixture is compiled only for emulator verification, never the normal application.
val citySearchFixture = providers.gradleProperty("actron.weather.verifyCitySearch").orElse("off").get()
require(citySearchFixture in setOf("off", "retry") && (citySearchFixture == "off" || releaseVerification != "off")) {
    "Weather city search fixture requires a release verification build"
}

// Only this explicit developer build includes the local protected owner screen.
val protectedOwnerDemo = providers.gradleProperty("actron.weather.protectedOwnerDemo").orElse("off").get()
require(protectedOwnerDemo in setOf("off", "on") && (protectedOwnerDemo == "off" || releaseVerification == "off")) {
    "The protected owner demo is not a release verification build"
}

android {
    sourceSets.named("main") {
        kotlin.directories += if (citySearchFixture == "retry") "src/verifyCitySearch/kotlin" else "src/onlineCitySearch/kotlin"
    }
    // Normal builds keep the synthetic protocol test-only; the explicit debug demo owns its copy.
    if (protectedOwnerDemo == "on") {
        sourceSets.named("debug") {
            kotlin.directories += listOf("src/protectedOwnerDemo/kotlin", "../debugTools/src/observationDemoJvmTest/kotlin", "../debugTools/src/observationWire/kotlin", "../../../verification/inspector-read-session/src/commonTest/kotlin", "../../../verification/inspector-read-session/src/streamJvmTest/kotlin")
            manifest.srcFile("src/protectedOwnerDemo/AndroidManifest.xml")
        }
        sourceSets.named("androidTest") {
            kotlin.directories += "src/protectedOwnerDemoAndroidTest/kotlin"
        }
    } else {
        sourceSets.named("androidTest") {
            kotlin.directories += listOf("../debugTools/src/observationDemoJvmTest/kotlin", "../debugTools/src/observationWire/kotlin", "../../../verification/inspector-read-session/src/commonTest/kotlin", "../../../verification/inspector-read-session/src/streamJvmTest/kotlin")
        }
    }
    namespace = "actron.example.weather.android"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()
    defaultConfig {
        applicationId = "actron.example.weather"
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.android.targetSdk
                .get()
                .toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = releaseVerification != "plain"
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (releaseVerification != "off") {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation(libs.coroutines.test)
    testImplementation(project(":actron-test"))
    androidTestImplementation(libs.coroutines.core)
    androidTestImplementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.11.0")
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation(project(":weather:shared"))
    debugImplementation(project(":weather:debugTools"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(libs.decompose.core)
    implementation("io.ktor:ktor-client-core:3.5.0")
    if (citySearchFixture == "retry") {
        implementation(libs.coroutines.core)
    }
    if (protectedOwnerDemo == "on") {
        debugImplementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
        debugImplementation(libs.coroutines.core)
    }
    implementation(libs.compose.material3)
}
