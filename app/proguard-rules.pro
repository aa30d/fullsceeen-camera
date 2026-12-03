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

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
