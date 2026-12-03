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

# MediaPipe creates its logger with FluentLogger.forEnclosingClass(). That method finds the
# class that asked for the logger by walking the stack for a FluentLogger frame
# (StackBasedCallerFinder.findLoggingClass -> CallerFinder.findCallerOf). R8 inlines those
# small methods into their callers in release builds, so the frame is gone and the static
# initialiser of Graph fails with "IllegalStateException: no caller found on the stack for:
# <FluentLogger>". Keeping the classes keeps their methods, and with them the frames.
-keep class com.google.common.flogger.** { *; }
-keep interface com.google.common.flogger.** { *; }

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
