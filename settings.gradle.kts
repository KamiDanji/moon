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
        google()
        mavenCentral()
    }
}

rootProject.name = "Moon"

include(":app")

include(":core:common")
include(":core:designsystem")
include(":core:database")
include(":core:security")
include(":core:notifications")
include(":core:updater")
include(":core:backup")

include(":domain")
include(":data")

include(":feature:home")
include(":feature:calendar")
include(":feature:logging")
include(":feature:insights")
include(":feature:settings")
