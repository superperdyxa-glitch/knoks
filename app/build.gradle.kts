import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.securevault.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.securevault.app"
        minSdk = 31
        targetSdk = 35
        versionCode = 16
        versionName = "0.10.0"
    }

    // Release-ключ хранится ВНЕ репозитория:
    //   ~/.android/securevault-release.keystore
    //   ~/.android/securevault-release.pass.txt
    // Без этих файлов релиз собирается без подписи (CI без секретов).
    signingConfigs {
        create("release") {
            val home = System.getProperty("user.home")
            val ks = File(home, ".android/securevault-release.keystore")
            val passFile = File(home, ".android/securevault-release.pass.txt")
            if (ks.exists() && passFile.exists()) {
                storeFile = ks
                storePassword = passFile.readText().trim()
                keyAlias = "securevault"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
        debug {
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
        viewBinding = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    testImplementation(libs.junit)
}
