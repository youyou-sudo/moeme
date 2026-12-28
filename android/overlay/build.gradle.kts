buildscript {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 9's built-in Kotlin uses this compiler/stdlib version; match
        // the kotlin-stdlib jar that ships through nsh.json.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.library") version "9.5.1"
}

android {
    namespace = "dev.moemo.overlay"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    // The host already ships com.longbridge.nsh.* and libnsh.so; both are
    // compile-only here so the AAR never packages a second copy.
    compileOnly(files("../libs/nsh.aar"))
    // Supplied by the app at runtime through nsh.json android.libraries.
    compileOnly(files("../libs/kotlin-stdlib-2.4.21.jar"))
}

tasks.register<Copy>("stageAar") {
    dependsOn("assembleRelease")
    from(layout.buildDirectory.file("outputs/aar/moemo-overlay-release.aar"))
    into(layout.projectDirectory.dir("../libs"))
    rename { "moemo-overlay.aar" }
}
