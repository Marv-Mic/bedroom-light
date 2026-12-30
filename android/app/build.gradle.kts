plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "mt.marvin.bedroomlight"
    compileSdk = 36

    defaultConfig {
        applicationId = "mt.marvin.bedroomlight"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // direct: from GitHub, updates itself. play: from Google Play, which does the updating and asks for a newer Android target.
    flavorDimensions += "store"
    productFlavors {
        create("direct") { dimension = "store" }
        create("play") { dimension = "store"; targetSdk = 36 }
    }

    signingConfigs {
        create("release") {
            // The keystore is created by the first GitHub build and encrypted with the KS_PASS repository secret.
            storeFile = file("release.p12")
            storeType = "pkcs12"
            storePassword = System.getenv("KS_PASS") ?: ""
            keyAlias = "light"
            keyPassword = System.getenv("KS_PASS") ?: ""
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Lets the app's own update button hand over to Google Play.
    "playImplementation"("com.google.android.play:app-update:2.1.0")
}
