# R8 code/resource shrinking is on for release (isMinifyEnabled/shrinkResources in
# app/build.gradle.kts). These rules protect everything the app reaches only via
# reflection, which R8 cannot see through and would otherwise strip or rename.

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
