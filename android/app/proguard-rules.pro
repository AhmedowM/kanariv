# Kanariv Android R8 / ProGuard rules

# Preserve JNI native entry points and C++ -> Java callbacks registered in
# android/jni_bridge.cpp and android/media_session_android.cpp.
-keep class com.kanariv.app.KanarivBridge {
    native <methods>;
    public <methods>;
    void on*(...);
}
-keep class * extends com.kanariv.app.KanarivBridge { *; }
-keep class com.kanariv.app.KanarivService { *; }
-keep class com.kanariv.app.MediaButtonReceiver { *; }
-keep class com.kanariv.app.KanarivApp { *; }

# Keep kotlinx.serialization serializers & companion descriptors
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.kanariv.**$$serializer { *; }
-keepclassmembers class com.kanariv.** {
    *** Companion;
}
-keepclasseswithmembers class com.kanariv.** {
    kotlinx.serialization.KSerializer serializer(...);
}
