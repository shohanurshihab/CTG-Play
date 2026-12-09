plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ctgplay.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ctgplay.app"
        minSdk = 24
        targetSdk = 34
        // every CI run gets a higher number, which is how the app knows a newer build exists
        val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionCode = run
        versionName = "1.0.$run"

        // The FFmpeg decoders carry native libraries for every CPU type, which made the APK huge and the in-app update
        // very slow to download. Phones and TVs are arm64 or arm32; x86 is only emulators.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        // Optional: bake a TMDB key into the APK (set the TMDB_API_KEY secret on GitHub).
        // It can also be typed in the app under Settings.
        val tmdbKey = System.getenv("TMDB_API_KEY") ?: ""
        buildConfigField("String", "TMDB_API_KEY", "\"$tmdbKey\"")
    }

    signingConfigs {
        // fixed key so each new build can install over the previous one (needed for in-app updates)
        create("fixed") {
            storeFile = file("ctgplay.jks")
            storeType = "jks"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            storePassword = "ctgplay123"
            keyAlias = "ctgplay"
            keyPassword = "ctgplay123"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
            // a debuggable build runs noticeably slower (no ahead-of-time optimisation); this is what users install
            isDebuggable = false
            // R8: drops unused library code and resources (smaller APK, quicker start). Names are kept (-dontobfuscate)
            // so nothing that looks things up by name can break; see app/proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    // FFmpeg software decoders (audio: AC3/EAC3/DTS/TrueHD/..., video: HEVC/VP9/AV1/...) as a fallback for the player
    implementation("com.github.anilbeesetti.nextlib:nextlib-media3ext:0.7.0")

    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("io.coil-kt:coil-compose:2.6.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
