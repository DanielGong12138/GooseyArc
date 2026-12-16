// SPDX-License-Identifier: GPL-3.0-only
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

rootProject.name = "gooseyarc"

include(
    ":app",
    ":core:model",
    ":core:i18n",
    ":core:designsystem",
    ":core:database",
    ":core:datastore",
    ":core:data",
    ":core:gamedata",
    ":core:storage",
    ":core:playstats",
    ":core:backup",
    ":engine:api",
    ":engine:runtime",
    ":cores:mock",
    ":cores:mgba",
    ":cores:fc",
    ":cores:melonds",
    ":feature:library",
    ":feature:saves",
    ":feature:dex",
    ":feature:game",
    ":feature:settings",
    ":feature:about",
)
