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
        versionCode = 7
        versionName = "1.6"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // 授權全文跟著安裝檔走，轉傳出去也看得到
    sourceSets["main"].assets.srcDir("../LICENSES")
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // 不在這裡簽章：正式金鑰由作者保管，不放進專案。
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
