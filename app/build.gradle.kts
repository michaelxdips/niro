plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing. The keystore is never committed; point the build at one with Gradle properties
// (niro.keystore.file / .alias / .storePassword / .keyPassword) or the NIRO_KEYSTORE_FILE /
// _ALIAS / _STORE_PASSWORD / _KEY_PASSWORD environment variables.
//
// When no keystore is supplied the release build falls back to the standard debug keystore so the
// minified APK can be installed and smoke-tested. That fallback fails closed: supplying a keystore
// path without the rest of the material (or pointing at a file that does not exist) stops the build
// instead of producing an unsigned or partially signed release APK.
val keystorePath = providers.gradleProperty("niro.keystore.file")
    .orElse(providers.environmentVariable("NIRO_KEYSTORE_FILE"))
    .orNull
val keystoreAlias = providers.gradleProperty("niro.keystore.alias")
    .orElse(providers.environmentVariable("NIRO_KEYSTORE_ALIAS"))
    .orNull
val keystoreStorePassword = providers.gradleProperty("niro.keystore.storePassword")
    .orElse(providers.environmentVariable("NIRO_KEYSTORE_STORE_PASSWORD"))
    .orNull
val keystoreKeyPassword = providers.gradleProperty("niro.keystore.keyPassword")
    .orElse(providers.environmentVariable("NIRO_KEYSTORE_KEY_PASSWORD"))
    .orNull

val releaseKeystore = keystorePath?.let { rootProject.file(it) }
if (releaseKeystore != null) {
    val missing = buildList {
        if (!releaseKeystore.isFile) add("niro.keystore.file (${releaseKeystore.path} does not exist)")
        if (keystoreAlias == null) add("niro.keystore.alias")
        if (keystoreStorePassword == null) add("niro.keystore.storePassword")
        if (keystoreKeyPassword == null) add("niro.keystore.keyPassword")
    }
    if (missing.isNotEmpty()) {
        throw GradleException(
            "Release signing is configured only partly: missing ${missing.joinToString()}. " +
                "Supply every niro.keystore.* input (or none, to use the debug-signed fallback).",
        )
    }
}

android {
    namespace = "com.niro.chat"
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "com.niro"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = keystoreStorePassword
                keyAlias = keystoreAlias
                keyPassword = keystoreKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // No committed keystore: use the supplied one, otherwise the debug keystore that every
            // debug build already needs. There is no unsigned release variant.
            signingConfig = if (releaseKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    sourceSets {
        getByName("androidTest") {
            // MigrationTestHelper resolves `schemas/<database canonical name>/<version>.json` from the
            // test APK's assets, so the committed Room schemas are packaged into the instrumentation
            // APK and the helper builds a fresh schema-3 database instead of touching the live one.
            assets.directories.add(rootProject.file("data/database/schemas").absolutePath)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:contracts"))
    implementation(project(":core:presentation"))
    implementation(project(":data:database"))
    implementation(project(":provider:cloud"))
    // Local GGUF provider: OFF by default, so nothing loads until the user enables it.
    implementation(project(":provider:local"))
    implementation(project(":core:tools"))
    implementation(project(":tool:builtin"))
    implementation(project(":tool:mcp"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    // Only used when the platform refuses a background foreground-service start.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)
}
