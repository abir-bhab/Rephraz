# proguard-rules.pro

# Keep Room entities and DAOs
-keep class com.abirhasanakib.rephraz.data.local.entity.** { *; }
-keep class com.abirhasanakib.rephraz.data.local.dao.** { *; }

# Keep enum names serialized to EncryptedSharedPreferences / looked up by name
-keepclassmembers enum com.abirhasanakib.rephraz.data.secure.KeyManager$Provider {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.data.network.AiCommand {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.engine.SpeedMode {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.engine.ModelClass {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.engine.ModelFamily {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.engine.KeyStatus {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}
-keepclassmembers enum com.abirhasanakib.rephraz.engine.ModelFailureKind {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static final <fields>;
}

# Keep OkHttp / Okio internals
-dontwarn okhttp3.internal.platform.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep security crypto classes (EncryptedSharedPreferences / Tink)
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }

# Keep Kotlin metadata for reflection used by Room
-keep class kotlin.Metadata { *; }
