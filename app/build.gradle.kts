import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun authConfig(key: String): String {
    val value = System.getenv(key) ?: providers.gradleProperty(key).orNull ?: localProperties.getProperty(key) ?: ""
    return value.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "com.aifusion.scanner"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.aifusion.scanner"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "0.10.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "FIREBASE_API_KEY", "\"" + authConfig("FIREBASE_API_KEY") + "\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"" + authConfig("FIREBASE_APP_ID") + "\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"" + authConfig("FIREBASE_PROJECT_ID") + "\"")
        buildConfigField("String", "FIREBASE_SENDER_ID", "\"" + authConfig("FIREBASE_SENDER_ID") + "\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"" + authConfig("GOOGLE_WEB_CLIENT_ID") + "\"")
    }
    buildFeatures { buildConfig = true }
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
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")

    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.17.0")
    implementation("com.google.mlkit:object-detection:17.0.2")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
