# R8 keep file for the release build (:app, isMinifyEnabled = true).
#
# Only entry points that a framework resolves by name belong here; everything else is expected to
# shrink. Run `./gradlew :app:assembleRelease` and install the APK after changing any rule.

# --------------------------------------------------------------------------------------------- Room
# Room loads the generated `<Database>_Impl` by name (`Class.forName`) and reflects over entity
# constructors in the generated cursor mappers.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase { <init>(); }

# ------------------------------------------------------------------- kotlinx.serialization (JSON)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# @Serializable classes and their generated `$serializer` companions are looked up reflectively.
-keep,includedescriptorclasses class com.niro.**$$serializer { *; }
-keepclassmembers class com.niro.** {
    *** Companion;
}
-keepclasseswithmembers class com.niro.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ------------------------------------------------------------------------------------------ OkHttp
# Platform detection instantiates TLS providers by name; the optional ones must not fail the build.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class okhttp3.internal.platform.** { *; }
-keepnames class okhttp3.** { *; }
