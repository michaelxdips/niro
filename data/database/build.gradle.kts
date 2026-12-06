plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.niro.data.database"
    compileSdk { version = release(37) }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

ksp {
    // Schemas are committed so migrations can be reviewed and tested rather than guessed.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":core:model"))
    // Session search exposes a tool-facing port; the adapter below implements it here, where the
    // database lives, instead of making tool:builtin depend on Room.
    implementation(project(":core:contracts"))
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.junit)
    // JVM SQLite for migration/refusal-rule tests. Room itself cannot be opened off-device (no
    // Robolectric and no androidx.sqlite JVM driver on this classpath), so the production SQL that
    // the DAO runs is executed against a real SQLite engine over JDBC instead. Version is pinned to
    // the artifact already present in the local Gradle cache so the test run needs no network.
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
}
