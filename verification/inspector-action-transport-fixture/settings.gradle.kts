pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content { excludeGroup("io.github.roman-n1") }
        }
        mavenCentral {
            content { excludeGroup("io.github.roman-n1") }
        }
    }
    versionCatalogs {
        create("libs") { from(files("../../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "actron-checkout-source-fixture"
include(":runtime", ":host")
