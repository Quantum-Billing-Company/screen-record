plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.quantumbilling.screenrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.quantumbilling.screenrecorder"
        minSdk = 26
        targetSdk = 36
        // CI sets the run number, so every Play upload gets a new version code.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Release signing from the ANDROID_KEYSTORE_* secrets (CI writes the file).
    // Without them the release build stays unsigned, as before.
    val keystoreFile = System.getenv("ANDROID_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystoreFile != null) create("release") {
            storeFile = keystoreFile
            storeType = System.getenv("ANDROID_KEYSTORE_TYPE") ?: "pkcs12"
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            if (keystoreFile != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { jniLibs { useLegacyPackaging = false } }
    androidResources { generateLocaleConfig = false }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// Builds the Rust core (../core) into src/main/jniLibs with cargo-ndk.
// Pass -PskipRust=true when the libraries are already there.
val rustAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val cargoBuild by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds libqrec_core.so for each ABI"
    workingDir = rootProject.file("core")
    val args = mutableListOf("cargo", "ndk", "--platform", "26")
    rustAbis.forEach { args += listOf("-t", it) }
    args += listOf("-o", project.file("src/main/jniLibs").absolutePath, "build", "--release")
    commandLine(args)
    inputs.dir(rootProject.file("core/src"))
    inputs.file(rootProject.file("core/Cargo.toml"))
    outputs.dir(project.file("src/main/jniLibs"))
}
if (project.findProperty("skipRust") != "true") {
    tasks.named("preBuild") { dependsOn(cargoBuild) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
