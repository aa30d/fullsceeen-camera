import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Short commit hash. It is written into the log of the app, so that a log can be traced to
// the build it came from. GitHub Actions sets GITHUB_SHA; a local build asks git.
val buildId: String = System.getenv("GITHUB_SHA")?.take(7)?.takeIf { it.isNotEmpty() }
    ?: runCatching {
        val process = ProcessBuilder("git", "rev-parse", "--short=7", "HEAD").start()
        process.inputStream.bufferedReader().readText().trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }
    ?: "local"

// Optional release signing. Provide the keystore through the environment (see the workflow).
val releaseKeystore = providers.environmentVariable("KEYSTORE_FILE").orNull
    ?.takeIf { it.isNotBlank() && file(it).exists() }

android {
    namespace = "com.aa30d.fullscreencamera"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aa30d.fullscreencamera"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        resValue("string", "build_id", buildId)

        ndk {
            // The MediaPipe native library is the bulk of the APK, so it is only packaged
            // for ARM. This also keeps the universal APK free of the x86 variants.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Without a keystore the release APK is signed with the standard Android debug key,
            // so that the artifact can be installed and tested right away.
            signingConfig = if (releaseKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    // One APK per ABI keeps the download small; the universal APK is there for convenience.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        // MediaPipe memory-maps the model, so it must be stored uncompressed.
        noCompress += "tflite"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "DebugProbesKt.bin",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.google.mediapipe:tasks-vision:1.2.2")
}
