import com.lagradost.cloudstream3.gradle.CloudstreamExtension
import com.android.build.gradle.BaseExtension

// 1. Define the repository first
val jitpack = maven {
    url = uri("https://jitpack.io")
}

buildscript {
    repositories {
        google()
        mavenCentral()
        // Add the repo here
        jitpack
    }

    dependencies {
        classpath("com.android.tools.build:gradle:8.7.3")
        // Use the short commit hash format which JitPack handles better than the full SNAPSHOT string
        classpath("com.github.recloudstream:gradle:-2024-05-15-1") 
        // If the above fails, try the exact commit hash again but with the following resolution strategy
        
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.1.0")
    }
    
    // 2. Force the resolution strategy for the classpath config specifically
    configurations.all {
        resolutionStrategy {
            force("com.github.recloudstream:gradle:master-32895aedb6-1")
        }
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
        jitpack
    }
}

fun Project.cloudstream(configuration: CloudstreamExtension.() -> Unit) = extensions.getByName<CloudstreamExtension>("cloudstream").configuration()

fun Project.android(configuration: BaseExtension.() -> Unit) = extensions.getByName<BaseExtension>("android").configuration()

subprojects {
    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")
    apply(plugin = "com.lagradost.cloudstream3.gradle")

    cloudstream {
        setRepo(System.getenv("GITHUB_REPOSITORY") ?: "Gumsei/Flix")
    }

    android {
        namespace = if (project.name == "ExampleProvider") "com.example" else "com.flixgaze"

        defaultConfig {
            minSdk = 21
            compileSdkVersion(35)
            targetSdk = 35
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }

        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
            kotlinOptions {
                jvmTarget = "1.8"
                freeCompilerArgs = freeCompilerArgs +
                    "-Xno-call-assertions" +
                    "-Xno-param-assertions" +
                    "-Xno-receiver-assertions" +
                    "-Xskip-metadata-version-check"
            }
        }
    }

    dependencies {
        val cloudstream by configurations
        val implementation by configurations

        cloudstream("com.lagradost:cloudstream3:pre-release")

        implementation(kotlin("stdlib"))
        implementation("com.github.Blatzar:NiceHttp:0.4.11")
        implementation("org.jsoup:jsoup:1.18.3")
        implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1")
    }
}

task<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
