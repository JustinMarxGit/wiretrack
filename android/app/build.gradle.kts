import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing comes from android/keystore.properties (never committed) or CI environment variables
val signing = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = signing.getProperty(key) ?: System.getenv(env)

android {
    namespace = "io.github.justinmarxgit.wiretrack"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.justinmarxgit.wiretrack"
        minSdk = 26
        targetSdk = 36
        // versionCode = major * 10000000 + minor * 100000 + patch * 1000 + build (test builds 1-98, the release 99)
        versionCode = 1300099
        versionName = "0.13.0"
        // The app checks GitHub for new versions; F-Droid builds turn this off (-Pwiretrack.selfUpdate=false)
        buildConfigField("boolean", "SELF_UPDATE",
            (project.findProperty("wiretrack.selfUpdate")?.toString() ?: "true"))
        buildConfigField("String", "REPO", "\"JustinMarxGit/wiretrack\"")
    }

    signingConfigs {
        create("release") {
            val store = signingValue("storeFile", "WIRETRACK_KEYSTORE")
            if (store != null) {
                storeFile = file(store)
                storePassword = signingValue("storePassword", "WIRETRACK_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "WIRETRACK_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "WIRETRACK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingValue("storeFile", "WIRETRACK_KEYSTORE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Reproducible builds for F-Droid: no build timestamps or dependency metadata blobs
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.tooling.preview)
    debugImplementation(libs.compose.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.browser)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.zxing.core)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.exifinterface)
    implementation(libs.osmdroid)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.okhttp)
    implementation(libs.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
