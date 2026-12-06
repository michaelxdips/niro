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

rootProject.name = "Niro"

include(
    ":app",
    ":core:model",
    ":core:contracts",
    ":core:presentation",
    ":core:tools",
    ":data:database",
    ":provider:cloud",
    ":provider:local",
    ":tool:builtin",
    ":tool:mcp",
)
