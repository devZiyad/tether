// SPDX-License-Identifier: GPL-3.0-or-later

pluginManagement {
    includeBuild("build-logic")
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
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "tether"

include(
    ":app",
    ":core:model",
    ":core:data",
    ":core:storage",
    ":core:sync",
    ":core:registry",
    ":core:session",
    ":core:saf",
    ":backend:webdav",
    ":backend:steam",
    ":transform",
    ":sdk",
    ":sdk-sample",
    ":registry-schema",
)
