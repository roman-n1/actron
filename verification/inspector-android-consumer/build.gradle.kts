import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.composeMultiplatform)
}

// The project itself is opt-in. Its release shell runs ordinary Stores without a listener or developer Activity.
android {
    namespace = "actron.developer.inspector.android"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()
    defaultConfig {
        applicationId = "actron.developer.inspector.android"
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.android.targetSdk
                .get()
                .toInt()
        versionCode = 1
        versionName = "1.0"
    }
    sourceSets.named("main") {
        kotlin.directories += rootProject.file("verification/inspector-read-session/src/consumerModel/kotlin").absolutePath
    }
    sourceSets.named("debug") {
        kotlin.directories +=
            listOf("commonTest", "streamJvmTest", "metadataJvmTest", "consumerJvmTest").map {
                rootProject.file("verification/inspector-read-session/src/$it/kotlin").absolutePath
            }
    }
    buildFeatures { compose = true }
    buildTypes {
        release {
            isMinifyEnabled = false
            // This opt-in witness is installed only on a disposable emulator.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11 } }

val publishedRepository = providers.gradleProperty("actron.inspector.publishedRepository")
val publicationGroup = providers.gradleProperty("actron.fork.group").get()
val publicationVersion = providers.gradleProperty("actron.fork.version").get()

dependencies {
    if (publishedRepository.isPresent) {
        val bom = "$publicationGroup:actron-bom:$publicationVersion"
        implementation(platform(bom))
        implementation("$publicationGroup:actron-statechart")
        debugImplementation(platform(bom))
        debugImplementation("$publicationGroup:actron-timetravel-compose")
    } else {
        implementation(project(":actron-statechart"))
    }
    implementation(libs.coroutines.core)
    debugImplementation(libs.serialization.json)
    debugImplementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(libs.compose.foundation)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
}

// Release evidence must resolve the actual external Maven binary, not a local project substitute.
tasks.register("verifyPublishedReleaseGraph") {
    group = "verification"
    doLast {
        check(publishedRepository.isPresent) { "Select the isolated Maven publication first" }
        val components =
            configurations
                .getByName("releaseRuntimeClasspath")
                .incoming.resolutionResult.allComponents
                .map { it.id }
        check(components.none { it is ProjectComponentIdentifier && it.projectPath != ":inspector-android-consumer" }) { "Source project substituted for the published release library" }
        val external = components.filterIsInstance<ModuleComponentIdentifier>()
        val actron = external.filter { it.group == publicationGroup }
        check(actron.all { it.version == publicationVersion })
        check(actron.map { it.module.removeSuffix("-android") }.toSet() == setOf("actron-bom", "actron-statechart")) { "Unexpected release Actron modules: $actron" }
        check(external.none { it.group.startsWith("io.opentelemetry") || it.group.startsWith("io.sentry") || it.group.startsWith("com.google.firebase") || it.group.startsWith("io.modelcontextprotocol") || (it.group == "io.ktor" && it.module.startsWith("ktor-server")) }) { "Unexpected release diagnostics or remote transport dependency" }
        val debug =
            configurations
                .getByName("debugRuntimeClasspath")
                .incoming.resolutionResult.allComponents
                .map { it.id }
        check(debug.none { it is ProjectComponentIdentifier && it.projectPath != ":inspector-android-consumer" }) { "Source project substituted for debug publication" }
        val debugActron = debug.filterIsInstance<ModuleComponentIdentifier>().filter { it.group == publicationGroup }
        check(debugActron.all { it.version == publicationVersion })
        check(debugActron.map { it.module.removeSuffix("-android") }.toSet().containsAll(setOf("actron-bom", "actron-statechart", "actron-timetravel", "actron-timetravel-compose")))
        logger.lifecycle("Actual independent release APK uses only BOM + external statechart; debug has separately selected tooling: $actron / $debugActron")
    }
}
