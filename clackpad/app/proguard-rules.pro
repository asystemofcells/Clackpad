# R8 code/resource shrinking is currently OFF for release (isMinifyEnabled and
# isShrinkResources are both false in app/build.gradle.kts — see the measured
# note there). Nothing in this file is read while that is the case; it is kept
# ready so the flip stays a one-line change. These rules protect everything the
# app reaches only via reflection, which R8 cannot see through and would
# otherwise strip or rename.

# CRITICAL: the WebView's JS bridge (AndroidBridge, in HorizKeebService.kt and
# PreviewBridge.kt) is invoked by the WebView's JS engine by METHOD NAME via
# reflection, not by any Kotlin/Java call site R8 can trace. Without this rule,
# every bridge.xxx() call from keyboard.html would silently stop working the
# moment R8 renamed or stripped the underlying method.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep,allowobfuscation @interface android.webkit.JavascriptInterface

# Keep line numbers (and the file-name attribute they need) for readable stack
# traces if a crash report ever needs symbolicating against the release mapping.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# MediaPipe tasks-genai references five com.google.protobuf.* annotation/marker
# classes that are not on the runtime classpath, and R8 treats missing classes as
# a hard error. Verified in DEBLOAT D6: with isMinifyEnabled = true and WITHOUT
# these five lines, :app:bundleRelease fails at minifyReleaseWithR8; with them it
# succeeds. Copied verbatim from the missing_rules.txt AGP generates. They are
# -dontwarn only, so they suppress a warning and keep nothing alive.
-dontwarn com.google.protobuf.Internal$ProtoMethodMayReturnNull
-dontwarn com.google.protobuf.Internal$ProtoNonnullApi
-dontwarn com.google.protobuf.ProtoField
-dontwarn com.google.protobuf.ProtoPresenceBits
-dontwarn com.google.protobuf.ProtoPresenceCheckedField
