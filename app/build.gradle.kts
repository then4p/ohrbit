plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ohrbit.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.ohrbit.app"
        minSdk = 31
        targetSdk = 37
        versionCode = 28
        versionName = "0.13.0"
        buildConfigField("boolean", "DIAG_LOGGING", "false")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release builds are signed with the key in OHRBIT_KEYSTORE (CI gets it from a GitHub secret);
    // without it they fall back to the local debug key, the same one CI uses.
    val keystore = System.getenv("OHRBIT_KEYSTORE")?.takeIf { it.isNotBlank() }?.let(::file)
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = keystore
            storePassword = System.getenv("OHRBIT_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("OHRBIT_KEY_ALIAS")
            keyPassword = System.getenv("OHRBIT_KEY_PASSWORD")
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DIAG_LOGGING", "true")
        }
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            // Shrink and optimise everything, not just AndroidX/Kotlin: Guava (via Media3), OkHttp,
            // Coil and the app itself were otherwise shipped whole.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The release with diagnostic file/logcat logging enabled (published alongside release
        // APKs), signed with the release key so it updates cleanly over a release install. Not
        // debuggable: a debuggable app runs mostly interpreted, which made every animation stutter.
        // It is profileable instead (src/dev/AndroidManifest.xml), for frame stats and simpleperf.
        create("dev") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            buildConfigField("boolean", "DIAG_LOGGING", "true")
            matchingFallbacks += "release"
        }
        // Optimised like release, but signed with the debug key so it installs over a debug
        // build. Use it to judge smoothness: debug builds of Compose are much slower.
        create("profile") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.database)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
