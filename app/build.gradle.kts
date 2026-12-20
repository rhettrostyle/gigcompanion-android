plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.thegigcompanion.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.thegigcompanion.android"
        minSdk = 26
        targetSdk = 36

        // Versioning Policy:
        // - Increment `versionCode` by +1 on every APK/AAB build (required for sideload upgrades & Google Play).
        // - Keep `versionName` aligned with SemVer / release milestones (e.g. "1.1.0", "1.1.1", "1.1.2").
        versionCode = 13
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ""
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
        buildConfig = true
    }
}

dependencies {
    // Core AndroidX & Material UI (dark cockpit launcher/setup shell)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.1")

    // Trusted Web Activity (TWA) & Chrome Custom Tabs
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.androidbrowserhelper:androidbrowserhelper:2.6.2")

    // Android Auto Car App Library (POI category + PlaceListMapTemplate)
    implementation("androidx.car.app:app:1.7.0")

    // Continuous Background Shift GPS (FusedLocationProvider)
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
}
