plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.screenlens"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.screenlens"
        minSdk = 30
        targetSdk = 35
        versionCode = 25
        versionName = "1.17"
    }
    // x86_64 is only for the emulator; drop it with -Pphone for a smaller APK.
    defaultConfig.ndk.abiFilters += if (project.hasProperty("phone")) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
    // The key lives in signing/ (not in git). Without it, only debug builds are possible.
    val secret = rootProject.file("signing/signing.properties")
    if (secret.exists()) {
        val pass = secret.readLines().first { it.startsWith("password=") }.substringAfter('=')
        signingConfigs.create("release") { storeFile = rootProject.file("signing/release.jks"); storePassword = pass; keyAlias = "app"; keyPassword = pass }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = true
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1") // bundled model, no Play download
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0") // runs the AI on the phone
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0") // live speech to the home PC
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
