pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Actron"
include(":actron-decompose")
include(":actron-compose")
include(":actron-test")
include(":actron-statechart")
include(":actron-timetravel")
include(":actron-diagnostics-sdk")
include(":actron-diagnostics-crashlytics")
include(":actron-timetravel-compose")
include(":resource-soak")
project(":resource-soak").projectDir = file("verification/resource-soak")
include(":weather", ":weather:shared", ":weather:debugTools", ":weather:androidApp", ":weather:desktopApp", ":weather:webApp")
project(":weather").projectDir = file("examples/weather")
listOf("shared", "debugTools", "androidApp", "desktopApp", "webApp").forEach { module ->
    project(":weather:$module").projectDir = file("examples/weather/$module")
}

include(":behaviour-review")
project(":behaviour-review").projectDir = file("verification/behaviour-review")

include(":nullability-guard")
project(":nullability-guard").projectDir = file("verification/nullability-guard")

include(":actron-persistence")

include(":actron-bom")

include(":developer-replay")
project(":developer-replay").projectDir = file("verification/developer-replay")
