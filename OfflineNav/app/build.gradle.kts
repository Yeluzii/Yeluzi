plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ychen.offlinenav"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ychen.offlinenav"
        minSdk = 26
        // 目标 33：避开 Android 14 对 registerReceiver 的强制 flag 校验（osmdroid 内部仍是旧写法）
        targetSdk = 33
        versionCode = 11
        versionName = "0.9.2"
    }

    buildTypes {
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

    packaging {
        resources {
            excludes += setOf("META-INF/*", "META-INF/versions/9/previous-compilation-data.bin")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
