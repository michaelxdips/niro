plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.niro.tool.builtin"
    compileSdk { version = release(37) }

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.consumer")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":core:tools"))
    // Compaction accounting must use the same estimator as the request projection, so the two can
    // never disagree about what a compacted context costs.
    implementation(project(":core:presentation"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    // Layer 1 execute_code runtime, behind the ScriptEngine port. Apache-2.0, one .so per ABI.
    implementation(libs.quickjs.kt)
    // Bundled on-device text recognition behind the OcrEngine port. The model ships inside the APK,
    // so image_ocr works offline and needs no Play Services download at first use.
    implementation(libs.mlkit.text.recognition)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
