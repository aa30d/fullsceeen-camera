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

# MediaPipe configures its graph with Protobuf messages. The lite runtime of Protobuf finds
# the fields of a message by name when it writes or reads it (MessageSchema), and R8 removes
# or renames them in release builds. MediaPipe then fails while it loads its graph with
# "Field typeUrl_ for com.google.protobuf.g not found". This is the rule that Protobuf
# itself recommends for the lite runtime.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
  <fields>;
}

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
