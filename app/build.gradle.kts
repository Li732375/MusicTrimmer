plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.musictrimmer"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.musictrimmer"
        minSdk = 29
        targetSdk = 35
        versionCode = 4
        versionName = "1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // 方便直接安裝。要上架 Google Play 時，請換成自己的簽章金鑰。
            signingConfig = signingConfigs.getByName("debug")
            vcsInfo.include = false
        }
    }
    packaging {
        dex.useLegacyPackaging = true // 壓縮 dex，讓 APK 檔案更小
        resources.excludes += listOf("META-INF/**", "kotlin/**", "DebugProbesKt.bin")
    }
    dependenciesInfo { includeInApk = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions",
        )
    }
}

// App 本身刻意不使用任何外部函式庫，讓安裝檔保持最小；以下只用於測試。
dependencies {
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
