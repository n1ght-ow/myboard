# Keep manifest-declared components
-keep class dev.cheng.keyboard.ime.KeyboardService { *; }
-keep class dev.cheng.keyboard.settings.SettingsActivity { *; }
-keep class dev.cheng.keyboard.update.InstallStatusReceiver { *; }

# Keep enum lookup for persisted enums
-keepclassmembers enum dev.cheng.keyboard.model.ThemeMode {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum dev.cheng.keyboard.model.ThemeStyle {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum dev.cheng.keyboard.model.SoundProfile {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum dev.cheng.keyboard.model.OneHandMode {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Tink protobuf classes used by androidx.security:security-crypto
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { *; }

# Suppress optional transitive warnings from OkHttp / Tink
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.crypto.tink.**
