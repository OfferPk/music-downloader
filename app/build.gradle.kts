plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.offerpk.musicdownloader"
    compileSdk = 36

    // Lint gate (v3.89): errors abort, warnings never
    // block. Explicit so a future AGP default change
    // cannot silently weaken or tighten the gate.
    // No baseline, no suppression — root fixes only.
    lint {
        abortOnError = true
        warningsAsErrors = false
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.offerpk.musicdownloader"
        minSdk = 26
        targetSdk = 36
        versionCode = 246
        versionName = "4.43"
        // App speaks English + Urdu only (v3.22 size audit):
        // drop every library translation we never show from
        // the APK instead of shipping ~40 unused locales.
        resConfigs("en", "ur")
        // v3.77 installing-stuck: ML Kit ships x86/x86_64
        // native libs that bloated the universal APK to
        // ~85 MB (install extract + dexopt stuck on
        // Chief's phone). yt-dlp only ever shipped ARM;
        // limit every APK to the two ARM ABIs we publish.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        // Update-save / real-download proof harness (v3.35):
        // androidTest only, nothing ships in the APK.
        // Custom runner on purpose: AndroidJUnitRunner (1.5.2
        // and 1.6.x alike) calls androidx.tracing.Trace
        // .endSection(), which the R8-shrunk release APK does
        // not carry — seeding against published v3.34 crashed
        // before any test ran (CI 50667155971 / 50674183476).
        testInstrumentationRunner =
            "com.offerpk.musicdownloader.ProofRunner"
    }

    // All debug builds share ONE signature, so a new version installs
    // over the old one (Android refuses an update whose signature
    // differs). The keystore is the standard Android debug key
    // (alias androiddebugkey, password "android") committed in the repo
    // — debug-only, never a release key. See README "In-app updates".
    //
    // DO NOT ROTATE this key casually (v2.56 decision): the installed
    // app only accepts updates signed with this same identity, so a
    // new key cannot install over it — every user would first have to
    // uninstall (losing app-private data; downloaded audio in shared
    // storage survives, library/favourites in the app database do
    // not) and then install fresh. Until that one-time migration is
    // deliberately chosen, safety comes from the update path instead:
    // pinned download URL, published SHA-256 + size verified before
    // install, and the signer-match check in UpdateLogic.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeType = "PKCS12"
            // v3.42: same certificate, every scheme on. Builds
            // shipped v2-only, and some phones then could not
            // read the archive signer at all — the updater
            // reported that as "signed differently" on Chief's
            // phone. v1+v2+v3 with the SAME key keeps the
            // identity (updates still install over the old app,
            // library untouched) while making the signer
            // readable through every PackageManager path.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            // v3.23 size audit: CI now ships THIS build instead of
            // the debug build. The debug APK carried the whole
            // material-icons-extended library and every unused
            // resource because R8 only ran here, in a build type
            // nobody built (dex alone was ~22 MiB of the 71 MiB
            // update). R8 shrink + unused-resource removal is the
            // biggest safe cut left; native libs are untouched.
            //
            // Signing identity is UNCHANGED on purpose: release is
            // signed with the same committed debug keystore, so
            // this installs over the old app and the library/data
            // survive. Rotating the key would force an uninstall
            // (see the DO-NOT-ROTATE note above) — not this change.
            // Names are not obfuscated yet (-dontobfuscate in
            // proguard-rules.pro): first prove shrink alone on a
            // real phone, obfuscation is a later, separate step.
            signingConfig = signingConfigs.getByName("debug")
            // v3.50 SELECTIVE REVERSE (Chief's order): back
            // to the unminified packaging of the era when
            // downloads worked on his phone (~71 MB,
            // Dec 16/17). R8 shrink arrived in v3.23 and
            // already proved it can strip code the
            // download path needs (commons-compress,
            // v3.35). A full code reverse would break the
            // library (DB 17 -> 10) and restore stale
            // yt-dlp clients, so only packaging reverses:
            // database, clients, categories, signing and
            // ABI splits stay current. The APK grows;
            // the arm64 split keeps Chief's download as
            // small as this packaging allows.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // Required by youtubedl-boom: the Python bundle is a zip
            // file named .so and must be extracted at install time.
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.zip.so"
            // v3.35: aria2c is never started (DownloadEngine inits
            // with withAria2c = false and no request passes an
            // external downloader), yet its bundle cost 9,846,414
            // compressed bytes in the v3.34 universal APK
            // (5,181,017 arm64-v8a / 4,665,397 armeabi-v7a) — about
            // a sixth of every update download. Excluding the two
            // unused files is packaging only: no feature, data,
            // database or signing change, and nothing the user
            // saved is deleted. CI proves the exclusion is safe:
            // the proof job installs v3.34, seeds a dummy
            // library/playlist/bookmark, updates over it with this
            // build, verifies every row and file survived, then
            // runs a real yt-dlp download + ffmpeg conversion on
            // an ARM emulator with these files absent.
            excludes += "**/libaria2c.so"
            excludes += "**/libaria2c.zip.so"
        }
    }

    // v3.29 ABI splits: youtubedl-boom ships arm64-v8a +
    // armeabi-v7a native libs only, and carrying BOTH in every
    // update cost ~45 MiB of the ~53 MiB download. CI now also
    // publishes one APK per ABI (same versionCode, same signing
    // identity, R8-minified as since v3.23) and the updater
    // fetches only the phone's own ABI, verified against that
    // split's own published size + SHA-256.
    //
    // The UNIVERSAL APK stays (isUniversalApk = true) under the
    // exact old asset name: every already-installed copy only
    // trusts that pinned asset, and a phone whose ABI is neither
    // split must never be stranded. Nothing is dropped — the
    // split is a smaller door to the same app, not a removal.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }
}

// Room writes the database schema here (exportSchema = true) so future
// migrations can be tested against the real schema instead of guessed.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    // ui-tooling-preview removed in v3.22 size audit: no
    // @Preview exists in the app, so it shipped unused.
    implementation(libs.androidx.compose.material3)
    // material-icons-extended stays: of the 28 Filled icons the UI uses,
    // most (Cloud, Download, LibraryMusic, MusicNote, Pause, Podcasts,
    // QueueMusic, SkipNext, Stop, ...) are not in material-icons-core,
    // so swapping to core would not compile; hand-writing 28 ImageVector
    // copies is the only alternative. With minify on, R8 strips every
    // unreferenced icon class, so the APK only carries the used ones.
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    // Scheduled auto-backup (v2.59): periodic work that survives
    // reboot; documentfile for the user-chosen SAF folder.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.documentfile)
    ksp(libs.androidx.room.compiler)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation(libs.coil.compose)
    // yt-dlp on the device (lite ffmpeg: audio extraction only, smaller APK).
    implementation(libs.youtubedl.boom.lite)
    implementation(libs.youtubedl.boom.commons)
    // Podcast Urdu on-device translation (model on demand, Wi-Fi).
    implementation(libs.mlkit.translate)
    testImplementation("junit:junit:4.13.2")
    // Real org.json for unit tests (Android stub throws otherwise).
    testImplementation("org.json:json:20240303")
    // Real SQLite for unit tests (v3.03): the migration tests run
    // every database migration's SQL against an in-memory database
    // seeded like a v1 library, instead of only asserting version
    // numbers. Test-only; nothing of it ships in the APK.
    testImplementation("org.xerial:sqlite-jdbc:3.45.3.0")
    // Instrumented proof harness (v3.35), test APK only.
    // JUnit assertions only; the runner is our own ProofRunner
    // (see testInstrumentationRunner note above).
    androidTestImplementation("junit:junit:4.13.2")
}
