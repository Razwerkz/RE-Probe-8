pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "RE Probe 8"

include(":app")
include(":core:plugin-api")
include(":core:diagnostics")
include(":core:agent")
include(":core:tether")
include(":core:rea")
include(":core:llm")
include(":core:nano")
include(":feature:inference")
include(":feature:self-diag")
include(":feature:usb")
include(":feature:hacking")
include(":feature:network")
include(":feature:bluetooth")
include(":feature:camera")
include(":feature:re")
