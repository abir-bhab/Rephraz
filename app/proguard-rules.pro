# proguard-rules.pro

# Keep Room entities and DAOs
-keep class com.swiftslate.data.local.entity.** { *; }
-keep class com.swiftslate.data.local.dao.** { *; }

# Keep OkHttp internals
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep security crypto classes
-keep class androidx.security.crypto.** { *; }

# Keep Kotlin metadata for reflection used by Room
-keep class kotlin.Metadata { *; }
