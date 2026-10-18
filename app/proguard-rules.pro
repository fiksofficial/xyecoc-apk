# -----------------------------------------------------------------------------
# Data Models & Serialization (GSON)
# -----------------------------------------------------------------------------
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

-keep class com.xyecoc.mail.data.model.** { *; }
-keepclassmembers class com.xyecoc.mail.data.model.** { *; }

-keepclassmembers enum * { *; }
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**

# -----------------------------------------------------------------------------
# Room Database
# -----------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase
-keep class com.xyecoc.mail.data.local.** { *; }
-keepclassmembers class com.xyecoc.mail.data.local.** { *; }
-dontwarn androidx.room.paging.**
-keep class * extends androidx.room.migration.Migration
-keepclassmembers class * {
    @androidx.room.TypeConverter *;
    @androidx.room.Dao *;
    @androidx.room.Entity *;
}

# -----------------------------------------------------------------------------
# Networking: OkHttp, Retrofit, Socket.IO
# -----------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-keepclassmembers class okhttp3.internal.publicsuffix.PublicSuffixDatabase {
    java.lang.String[] PUBLIC_SUFFIX_LIST;
}

-dontwarn retrofit2.**
-keep class retrofit2.** { *; }
-keepattributes Exceptions
-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}

-keep class io.socket.** { *; }
-keepclassmembers class io.socket.** { *; }
-dontwarn io.socket.**

# -----------------------------------------------------------------------------
# Kotlin Coroutines
# -----------------------------------------------------------------------------
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keepclassmembernames class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# -----------------------------------------------------------------------------
# WorkManager
# -----------------------------------------------------------------------------
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# -----------------------------------------------------------------------------
# Coil & Media3
# -----------------------------------------------------------------------------
-keep class coil.** { *; }
-dontwarn coil.**
-dontwarn androidx.media3.**

# -----------------------------------------------------------------------------
# Google Credential Manager (Google Password Manager & Passkeys)
# -----------------------------------------------------------------------------
-keep class androidx.credentials.** { *; }
-dontwarn androidx.credentials.**
-keep class com.google.android.gms.auth.api.identity.** { *; }
-dontwarn com.google.android.gms.auth.api.identity.**
-keep class com.google.android.libraries.identity.** { *; }
-dontwarn com.google.android.libraries.identity.**

# -----------------------------------------------------------------------------
# Android Logging Optimization (Strip verbose logs in release)
# -----------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
}

