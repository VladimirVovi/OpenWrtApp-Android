plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.vladimirvovi.openwrtapp"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.vladimirvovi.openwrtapp"
        minSdk = 24
        targetSdk = 34
        versionCode = 199
        versionName = "1.0.1 (199)"
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("signing/openwrtapp-release.jks")
            storePassword = "PM7BLFqbN0Pou1MiZfvTPSlI"
            keyAlias = "openwrtapp_release"
            keyPassword = "PM7BLFqbN0Pou1MiZfvTPSlI"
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.github.mwiede:jsch:0.2.18")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
