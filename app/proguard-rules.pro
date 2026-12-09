# kotlinx.serialization: keep generated serializers of our DTOs.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-keepclassmembers @kotlinx.serialization.Serializable class com.smartiptv.multiplayer.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.smartiptv.multiplayer.**$$serializer { *; }
# Retrofit service interfaces
-keep,allowobfuscation interface com.smartiptv.multiplayer.playlist.xtream.XtreamApi
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ONNX Runtime (caption translation): its JNI code creates these classes and reads their
# fields by name, and the AAR ships no keep rules of its own.
-keep class ai.onnxruntime.** { *; }
