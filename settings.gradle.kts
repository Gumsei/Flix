pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://jitpack.io")
    }
    
    plugins {
        id("com.android.application") version "8.7.3" apply false
        id("org.jetbrains.kotlin.android") version "2.1.0" apply false
        // Explicitly pin the exact commit hash here
        id("com.lagradost.cloudstream3.gradle") version "master-32895aedb6-1" apply false
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
    
    // Define the library versions for your modules to use
    versionCatalogs {
        create("cloudstreamLibs") {
            library("cloudstream", "com.lagradost:cloudstream3:pre-release")
            library("httpclient", "com.github.Blatzar:NiceHttp:0.4.11")
            library("jsoup", "org.jsoup:jsoup:1.18.3")
        }
    }
}

rootProject.name = "Flix"

include(":app")
include(":FlixGazeProvider")
include(":BingeBangProvider")
