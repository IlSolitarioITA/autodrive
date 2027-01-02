# Keep ONNX Runtime Java/JNI classes for openWakeWord ("Hey Jarvis")
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Keep kotlinx.serialization protocol DTOs (including LyricLine & MediaLyricsState)
-keep class com.autodrive.protocol.** { *; }

# Keep JarvisAiBrain JSON response DTOs
-keep class com.autodrive.phone.voice.JarvisAiAction { *; }
-keep class com.autodrive.phone.voice.JarvisAiAction$** { *; }
