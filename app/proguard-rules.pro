# MediaPipe reaches its Java classes from native code (JNI), so their names and
# members must survive shrinking and obfuscation.
-keep class com.google.mediapipe.** { *; }
-keep interface com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Optional dependencies referenced by MediaPipe that are not packaged.
-dontwarn com.google.auto.value.**
-dontwarn com.google.protobuf.**
-dontwarn javax.annotation.**
-dontwarn androidx.annotation.**

# MediaPipe logs through Flogger, which finds the class that wrote a message by looking
# for its own frame on the stack. R8 inlines those small helper methods away in release
# builds, so the frame is gone and MediaPipe fails while it initialises its graph with
# "IllegalStateException: no caller found on the stack for:
# com.google.common.flogger.api.Logger". Keeping the classes keeps their frames.
-keep class com.google.common.flogger.** { *; }
-keep interface com.google.common.flogger.** { *; }

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
