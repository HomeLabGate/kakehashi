// AGP 9 compiles Kotlin itself, so there is no separate Kotlin plugin.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "app.nagisumi.kakehashi"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.nagisumi.kakehashi"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "android.test.InstrumentationTestRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { abortOnError = true }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
