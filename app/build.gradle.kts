plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kamiclip.kaminarich"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kamiclip.kaminarich"
        minSdk = 24
        targetSdk = 35
        versionCode = 12
        versionName = "3.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Signing credentials are passed as -P Gradle properties, never committed.
    // Environment variables do not reach a reused Gradle daemon on this device,
    // so they cannot be used here. Without the properties the release build is
    // simply left unsigned instead of failing.
    val ksFile = file("/storage/emulated/0/islandmanager/app/batteryhoney.jks")
    val ksStorePass = (findProperty("kamiclip.storePassword") as String?)?.ifBlank { null }
    val ksAlias = (findProperty("kamiclip.keyAlias") as String?)?.ifBlank { null }
    val ksKeyPass = (findProperty("kamiclip.keyPassword") as String?)?.ifBlank { null }
    val canSign = ksFile.exists() && !ksStorePass.isNullOrBlank() &&
            !ksAlias.isNullOrBlank() && !ksKeyPass.isNullOrBlank()

    signingConfigs {
        if (canSign) {
            create("release") {
                storeFile = ksFile
                storePassword = ksStorePass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (canSign) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // FFmpegKit full-gpl: x264 + AAC, 9:16 render. Maintained fork
    // (dev.ffmpegkit-maintained) of the retired com.arthenica line: same
    // package/API, native libs rebuilt with 16 KB page alignment so the
    // APK installs on 16 KB-page devices (Android 15, e.g. Poco F7).
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-full-gpl:8.1.9")
    // YouTube extraction. v0.24 and older get zero streams now; v0.27.1 matches current YouTube.
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json stub returns null/0 from every method on the JVM. The
    // real one is needed so the model round trip tests exercise real parsing.
    testImplementation("org.json:json:20240303")
}
