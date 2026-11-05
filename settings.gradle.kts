pluginManagement {
    repositories {
        // Mirrors first: they make dependency resolution reliable from mainland China.
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // FFmpegKitNext is not published anywhere: the AAR is built locally and installed into this
        // repository (see README "FFmpegKitNext"). Listed first so a stale remote cannot win.
        maven { url = uri(rootDir.resolve("third_party/ffmpeg-kit-next-maven")) }
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/public")
        google()
        mavenCentral()
    }
}

rootProject.name = "moemo"
include(":app")
