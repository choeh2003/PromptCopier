plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.choeh.promptcopier"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.choeh.promptcopier"
        minSdk = 26
        targetSdk = 34
        versionCode = 13
        versionName = "2.2"
    }

    signingConfigs {
        create("fixed") {
            storeFile = file("fixed.keystore")
            storePassword = "promptcopier"
            keyAlias = "promptcopier"
            keyPassword = "promptcopier"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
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
}

dependencies {
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("androidx.webkit:webkit:1.11.0")
}
