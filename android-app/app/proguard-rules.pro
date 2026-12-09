# Reglas R8 / ProGuard para DBA Censo Altamira (Offline-First)

-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,SourceFile,LineNumberTable
-keepattributes *Annotation*

# kotlinx.serialization
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class org.dbacenso.field.data.remote.dto.**$$serializer { *; }
-keepclassmembers class org.dbacenso.field.data.remote.dto.** {
    *** Companion;
}
-keep,includedescriptorclasses class org.dbacenso.field.domain.model.**$$serializer { *; }
-keepclassmembers class org.dbacenso.field.domain.model.** {
    *** Companion;
}
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# Room y entidades SQLite locales
-keep class * extends androidx.room.RoomDatabase
-keep class org.dbacenso.field.data.local.** { *; }

# WorkManager y foreground service
-keep class org.dbacenso.field.data.sync.** { *; }
-keep class org.dbacenso.field.service.** { *; }

# MapLibre Native (JNI / GL)
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# JTS Topology Suite
-keep class org.locationtech.jts.** { *; }
-dontwarn org.locationtech.jts.**

# OkHttp / Okio / TLS en JVM/Android
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
