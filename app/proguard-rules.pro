# Keep ffmpeg-kit JNI bindings
-keep class com.arthenica.ffmpegkit.** { *; }
# NewPipeExtractor uses reflection-free JSON parsing but keep annotations
-dontwarn com.github.spotbugs.**
