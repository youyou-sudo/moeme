plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.moemo.app"
    // The Compose alpha BOM (which is what carries the M3 Expressive motion APIs — see
    // gradle/libs.versions.toml) requires the 37.1 minor platform. The compileSdk block is how
    // AGP 9.4+ expresses a minor API level; `compileSdk = 37` cannot.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    // Pinned so the build never tries to fetch an NDK that is not installed.
    ndkVersion = "30.0.15729638"

    defaultConfig {
        applicationId = "com.moemo.app"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Vendored libwebp, built per ABI that Application.mk lists.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Animated WebP transcoding (app/src/main/jni).
    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }

    buildTypes {
        release {
            // Signed with the debug key so a release build can be dropped over an installed debug
            // build on a dev device without uninstalling, which would wipe the imported stickers.
            signingConfig = signingConfigs.getByName("debug")
            // R8 is what keeps the release APK small: without it every class of every dependency
            // ships, including the ~32k unused icon classes in material-icons-extended (that
            // artifact alone was 28 MB of classes.dex). Shrinking resources goes with it.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = false
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
        )
        // gifsicle is executed as a child process, not loaded with dlopen: it has to exist as a file
        // on disk, and Android only allows executing files in the read-only native library directory
        // — which is only populated when the libraries are extracted from the APK at install time.
        jniLibs.useLegacyPackaging = true
    }

    // The OCR .onnx models are deliberately *not* in `noCompress`: PaddleOcr reads them whole
    // (`assets.open(...).readBytes()`) into an ORT session, so nothing mmaps them from the APK and
    // deflating them only shrinks the download.
}

// The OCR graphs are 21 MB of assets. Release builds fetch them on first use (OcrModelStore); only
// the debug source set may bundle them, so a debug build can run OCR with no network. Fail loudly
// if they are ever put back under main instead of silently shipping a 38 MB release APK again.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        val bundled = file("src/main/assets/models/ocr")
        val hasModels = bundled.isDirectory && bundled.walkTopDown().any { it.isFile }
        check(!hasModels) {
            "${bundled.path} would be packaged into the release APK. Move it to " +
                "src/debug/assets/models/ocr (or delete it); release builds download OCR models at runtime."
        }
    }
}

// The hot-path benchmark is opt-in (`-PmoemoBench=true`) so the ordinary test run stays fast and
// free of timing noise; the flag is forwarded to the test JVM because the daemon's environment is
// not where the switch lives.
tasks.withType<Test>().configureEach {
    systemProperty("moemo.bench", providers.gradleProperty("moemoBench").getOrElse("false"))
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.material.color.utilities)
    implementation(libs.reorderable)

    // WebM / animated WebP to GIF: the bot's FFmpeg command, run through FFmpegKitNext. The AAR is
    // not published; it is built locally and resolved from third_party/ffmpeg-kit-next-maven.
    implementation(libs.ffmpeg.kit.next)

    // On-device PaddleOCR (PP-OCR) inference for the OCR text field.
    implementation(libs.onnxruntime.android)

    // Floating ball / sticker window: mainstream system-window library with anchor-based
    // positioning, screen-space drag deltas and built-in position persistence.
    implementation(libs.floatingx.system)
    implementation(libs.floatingx.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// I have nothing but my burger and I want nothing more
