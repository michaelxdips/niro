plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.niro.provider.local"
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
    api(project(":core:contracts"))
    implementation(libs.kotlinx.coroutines.core)
    // Pure-Java SSH-2 transport. BSD-style licence, no JNI, no Android dependency, so the pinning
    // behaviour is exercised by plain JVM tests.
    implementation(libs.jsch)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
