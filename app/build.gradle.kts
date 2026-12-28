import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProperties = Properties().apply {
    val propsFile = rootProject.file("key.properties")
    if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
    }
}

fun resolveSigningValue(propKey: String, envKey: String): String? {
    val fromFile = keystoreProperties.getProperty(propKey)?.trim()
    if (!fromFile.isNullOrEmpty()) return fromFile
    return System.getenv(envKey)?.trim()?.ifEmpty { null }
}

val releaseStoreFilePath = resolveSigningValue("storeFile", "KEYSTORE_PATH")
val releaseStorePassword = resolveSigningValue("storePassword", "KEYSTORE_PASSWORD")
val releaseKeyAlias = resolveSigningValue("keyAlias", "KEY_ALIAS")
val releaseKeyPassword = resolveSigningValue("keyPassword", "KEY_PASSWORD")
val hasReleaseSigning = !releaseStoreFilePath.isNullOrEmpty() &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrEmpty() &&
    !releaseKeyPassword.isNullOrEmpty()

val debugKeystorePath = System.getenv("DEBUG_KEYSTORE_PATH")?.trim()?.ifEmpty { null }
val hasExplicitDebugSigning = !debugKeystorePath.isNullOrEmpty()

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
        versionCode = 39
        versionName = "1.3.0"

        // StackPilot is Pro, and unlocked for everyone during the Founding Beta.
        buildConfigField("boolean", "PRO_STACK_PILOT_ENABLED", "true")
        // 1 = own waits and notes only (beta), 2 = shared between drivers (launch event), 3 = also by day and hour.
        buildConfigField("int", "DRIVER_SHARING_STAGE", "1")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        getByName("debug") {
            if (hasExplicitDebugSigning) {
                storeFile = file(debugKeystorePath!!)
                storePassword = System.getenv("DEBUG_KEYSTORE_PASSWORD")?.trim()?.ifEmpty { "android" } ?: "android"
                keyAlias = System.getenv("DEBUG_KEY_ALIAS")?.trim()?.ifEmpty { "androiddebugkey" } ?: "androiddebugkey"
                keyPassword = System.getenv("DEBUG_KEY_PASSWORD")?.trim()?.ifEmpty { "android" } ?: "android"
            }
        }
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("boolean", "ENABLE_BETA_UPDATER", "false")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ""
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "ENABLE_BETA_UPDATER", "true")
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

    // Trusted Web Activity (TWA), Chrome Custom Tabs & Geolocation Delegation
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.androidbrowserhelper:androidbrowserhelper:2.6.2")
    implementation("com.google.androidbrowserhelper:locationdelegation:1.1.2")

    // Android Auto Car App Library (information panel)
    implementation("androidx.car.app:app:1.7.0")

    // Continuous Background Shift GPS (FusedLocationProvider)
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
