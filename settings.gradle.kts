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

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "V-Player"

// Application shell
include(":app")

// Core infrastructure & shared layers (ready for future :feature:video expansion)
include(":core:designsystem")
include(":core:data")
include(":core:player")

// Feature modules (MVVM + Compose)
include(":feature:library")
include(":feature:player")
include(":feature:video")
