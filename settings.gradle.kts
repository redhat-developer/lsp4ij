pluginManagement {
    repositories {
        // The libraries which the plugins of the build use come from Maven Central, where they are published, and not
        // through the redirect of the Gradle Plugin Portal to Maven Central: a 404 on that path, which Gradle doesn't
        // retry as it does a network error (gradle.properties), failed the build with "Could not find" for each of
        // them. The Gradle Plugin Portal still gives the plugins which only it has, and their markers.
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "lsp4ij"

include("notebook")
