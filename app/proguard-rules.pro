# Keep JNI entry points used by the animated WebP transcoder and its frame decoder.
-keepclasseswithmembernames class com.moemo.app.media.AnimatedTranscoder {
    native <methods>;
}

-keepclasseswithmembernames class com.moemo.app.media.AnimatedWebpDecoderKt {
    native <methods>;
}

# FFmpegKitNext is a thin Kotlin wrapper over JNI. R8 must not rename or drop the session/callback
# types the native layer and the protocol handlers reach for, or a conversion fails at runtime with a
# missing class instead of a build error.
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }

# ONNX Runtime's Java API is driven from native code: libonnxruntime4j_jni.so looks classes and
# methods up by name. Once R8 is enabled, renaming or removing anything under ai.onnxruntime
# shows up as an OCR engine that silently fails to start, not as a build error — so pin it.
-keep class ai.onnxruntime.** { *; }
