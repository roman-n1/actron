pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
    plugins { id("org.jetbrains.kotlin.jvm") version providers.gradleProperty("probe.kotlin").get() }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                maven {
                    name = "ActronUnderTest"
                    url = uri(providers.gradleProperty("probe.repository").get())
                }
            }
            filter { includeGroup(providers.gradleProperty("probe.group").get()) }
        }
        mavenCentral()
    }
}

rootProject.name = "actron-jvm-binary-upgrade"
