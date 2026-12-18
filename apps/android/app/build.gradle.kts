import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes from environment variables (GitHub Actions secrets in CI, the same names as Tidepool's,
// or exported locally). Without them the release build falls back to the debug key.
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")

// One version for the whole repository: the VERSION file at its root. versionCode is derived from it
// (major * 1,000,000 + minor * 1,000 + patch), so every release can update the one before it.
val appVersion: String = rootProject.file("../../VERSION").takeIf { it.exists() }?.readText()?.trim() ?: "0.0.0"
val appVersionCode: Int = appVersion.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    .let { (it.getOrElse(0) { 0 } * 1_000_000) + (it.getOrElse(1) { 0 } * 1_000) + it.getOrElse(2) { 0 } }.coerceAtLeast(1)
val hasReleaseKey = keystorePath != null && file(keystorePath).exists()

android {
    namespace = "com.au12.glovebox"
    compileSdk = 36
    // CANary's engine (C, app/src/main/cpp) for running its checks on the phone.
    ndkVersion = "29.0.14206865"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    defaultConfig {
        applicationId = "com.au12.glovebox"
        minSdk = 31
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "glovebox"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("screenshots.dir", rootProject.file("../../docs/screenshots").absolutePath)
            // ./gradlew :app:testDebugUnitTest -PrecordScreenshots  -> refresh docs/screenshots/*.png
            it.systemProperty("screenshots.record", project.hasProperty("recordScreenshots").toString())
            // ./gradlew :app:testDebugUnitTest --tests '*FuzzTest' -PfuzzSeconds=600  -> a long fuzzing run (CI runs a short one)
            it.systemProperty("fuzz.seconds", (project.findProperty("fuzzSeconds") ?: "8").toString())
            (project.findProperty("fuzzSeed"))?.let { seed -> it.systemProperty("fuzz.seed", seed.toString()) }
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.12.4")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-service:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    // Only used to observe whether the phone is projecting to Android Auto (CarConnection).
    implementation("androidx.car.app:app:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Scanning the "Link a phone" QR code (Apache-2.0; uses the camera only while the scanner is open).
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
    // The real org.json for JVM tests (android.jar only has stubs).
    testImplementation("org.json:json:20250517")
    // Screen smoke tests: render every screen on the JVM (Robolectric native graphics) and save PNGs.
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
