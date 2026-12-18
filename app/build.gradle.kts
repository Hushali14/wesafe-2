plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bhanu.wesafe"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bhanu.wesafe"
        // 26 = Android 8.0, the first version with LocalOnlyHotspot
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "2.0"
    }

    // A fixed signing key, so every new build installs as an update over the previous one.
    // This is a sideload key for personal use (it is not a Play Store key).
    signingConfigs {
        create("sideload") {
            storeFile = file("wesafe-sideload.jks")
            storePassword = "wesafe-sideload"
            keyAlias = "wesafe"
            keyPassword = "wesafe-sideload"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    lint {
        checkReleaseBuilds = true
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.squareup.okhttp3:okhttp:4.10.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.10.0")
}
