plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.niro.core.presentation"
    compileSdk { version = release(37) }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":core:model"))
    api(project(":core:contracts"))
    // The turn budget is shared with the tool driver, which lives in :core:tools.
    implementation(project(":core:tools"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
