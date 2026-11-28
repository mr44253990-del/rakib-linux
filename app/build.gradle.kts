plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.rakib.linux"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rakib.linux"
        minSdk = 24
        // v1.2: targetSdk 28 on purpose (Termux does the same). Android 10+
        // blocks execve() of binaries in an app's writable app-data dir
        // for apps targeting API 29+ (error=13, Permission denied) — the
        // exact failure on the user's Infinix (Android 13). Target 28
        // exempts the app from that rule, so the copied-binary fallback
        // works again. Trade-off, stated honestly in the README: this APK
        // is sideload-only and could not be published on Google Play
        // (Play requires targetSdk 34). compileSdk stays 34.
        targetSdk = 28
        versionCode = 3
        versionName = "1.2.0"

        // ARM64 only — the only ABI Rakib Linux supports (proot + ARM64 rootfs).
        // This is the single biggest APK-size win after not bundling a rootfs.
        ndk {
            abiFilters += "arm64-v8a"
        }
        // English only for v1 (all in-app text is English; the game-style
        // Bengali chat of the user is not part of the app UI).
        resourceConfigurations += listOf("en")

        // Exposed to Diagnostics so the user can see the build-time value.
        // (In Kotlin DSL this belongs in defaultConfig, not at android level.)
        buildConfigField("boolean", "EXTRACT_NATIVE_LIBS", "true")
    }

    signingConfigs {
        // Release signing comes from environment variables (GitHub Secrets
        // in CI). Without them the release APK builds unsigned.
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (ksPath != null && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (ksPath != null && file(ksPath).exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Deliberate (v1.2): targetSdk 28 is required so proot can exec
        // from app storage (Android 10+ blocks it for targetSdk 29+).
        // This APK is sideload-only and will never go on Google Play,
        // so the Play target-API rule does not apply — silence just
        // that one check instead of weakening the whole lint gate.
        disable += "ExpiredTargetSdkVersion"
    }

    packaging {
        jniLibs {
            // v1.2: legacy packaging stores the .so files UNCOMPRESSED in
            // the APK, so the installer extracts them as real files into
            // /data/app/<pkg>/lib/arm64. With useLegacyPackaging=false
            // (the v1.0/v1.1 setting) they stay inside the APK and
            // nativeLibraryDir is EMPTY on the device — the v1.0 failure.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Room — installed-apps / distros / sessions persistence (SQLite).
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // WorkManager — deferrable follow-up work (SHA-256 verify, extract,
    // post-install steps) with constraints + retry/backoff.
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // tar.gz rootfs extraction (Ubuntu Base tarballs, OCI layers).
    implementation("org.apache.commons:commons-compress:1.26.2")
    // XZ decompression for .deb fallback downloads (Termux proot .debs
    // contain data.tar.xz; commons-compress needs xz-java on the classpath).
    implementation("org.tukaani:xz:1.9")

    // Unit tests (DebExtractorTest downloads the real Termux .debs).
    testImplementation("junit:junit:4.13.2")

    // Termux terminal libraries (GPLv3) via JitPack — real terminal UI + PTY.
    // See https://github.com/termux/termux-app/wiki/Termux-Libraries
    implementation("com.github.termux.termux-app:termux-shared:v0.118.3")
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.3")
    implementation("com.github.termux.termux-app:terminal-view:v0.118.3")
    implementation("com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava")
}
