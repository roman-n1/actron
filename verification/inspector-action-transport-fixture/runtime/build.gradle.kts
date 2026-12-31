import org.gradle.api.attributes.java.TargetJvmVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.kotlinMultiplatform) }

// Standalone, unpublished local project. No ordinary Actron dependency.
group = "actron.checkout.debug"
version = "0.local"
val sourceRoot = File(providers.gradleProperty("fixture.sourceRoot").get()).canonicalFile

kotlin {
    jvm {
        attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 11)
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    }
    sourceSets {
        commonMain {
            kotlin.setSrcDirs(
                listOf(
                    sourceRoot.resolve("actron-statechart/src/commonMain/kotlin"),
                    sourceRoot.resolve("fixture-runtime/src/commonMain/kotlin"),
                ),
            )
            dependencies { api(libs.coroutines.core) }
        }
        jvmMain {
            dependencies {
                implementation(libs.serialization.json)
                implementation("org.jetbrains.kotlinx:atomicfu:0.28.0")
            }
            kotlin.setSrcDirs(
                listOf(
                    sourceRoot.resolve("actron-statechart/src/jvmAndroidMain/kotlin"),
                    sourceRoot.resolve("fixture-runtime/src/jvmMain/kotlin"),
                ),
            )
        }
    }
}
