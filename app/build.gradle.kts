plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.aifusion.scanner"
    compileSdk = 35
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "com.aifusion.scanner"
        minSdk = 27 // Qualcomm standalone QNN Android plugin requires API 27+
        targetSdk = 35
        versionCode = 10
        versionName = "0.10.0"
    }
    // Ship ABI-specific APKs instead of a huge four-ABI universal APK.
    // Keep arm64 for modern phones, armeabi-v7a for older phones and x86_64 for emulator CI.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")

    // Camera foundation
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")

    // On-device vision modules: live object detection, OCR and barcode/QR.
    implementation("com.google.mlkit:object-detection:17.0.2")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // ONNX Runtime + Qualcomm's standalone QNN plugin (Android ARM64).
    // QNN EP 2.9.0 is validated with ORT 1.30.0 and QAIRT/QNN runtime 2.53.0.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.30.0")
    implementation("com.qualcomm.qti:onnxruntime-android-qnn:2.9.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")

    // Local depth / reconstruction runtime
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.17.0")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}