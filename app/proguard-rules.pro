# ==============================================================================
# PocketAgent R8 / ProGuard Rules (Release Minify + Shrink Resources)
# ==============================================================================

-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# Keep kotlinx.serialization annotations, serializers, and Companion objects
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.pocketagent.app.**$$serializer { *; }
-keepclassmembers class com.pocketagent.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocketagent.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.pocketagent.app.** { *; }

# Keep all Android components declared in AndroidManifest.xml
-keep class com.pocketagent.app.PocketAgentApp { *; }
-keep class com.pocketagent.app.MainActivity { *; }
-keep class com.pocketagent.app.service.AgentForegroundService { *; }
-keep class com.pocketagent.app.accessibility.PocketAccessibilityService { *; }
-keep class com.pocketagent.app.notifications.PocketNotificationListener { *; }
-keep class com.pocketagent.app.scheduler.ScheduledTaskReceiver { *; }
-keep class com.pocketagent.app.scheduler.BootReceiver { *; }

# OkHttp / Okio optional platform dependencies
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
