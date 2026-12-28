import org.jetbrains.kotlin.gradle.dsl.JsModuleKind
plugins { kotlin("multiplatform") version "2.4.21" }
kotlin {
    js {
        nodejs()
        binaries.executable()
        compilerOptions { moduleKind.set(JsModuleKind.MODULE_PLAIN) }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir("../../../../actron-statechart/src/commonMain/kotlin")
            dependencies { implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0") }
        }
        jsMain { kotlin.srcDir("../../../../actron-statechart/src/noFileSystemMain/kotlin") }
    }
}
