# R8 code/resource shrinking is OFF by default for release (isMinifyEnabled is
# gated on -Pclackpad.minify=true and isShrinkResources is false in
# app/build.gradle.kts — see the measured note there). These rules are what a
# -Pclackpad.minify=true build runs with; they protect everything the app reaches
# only via reflection, JNI, the manifest or a name string, which R8 cannot see
# through and would otherwise strip or rename. ProguardRulesTest pins each group
# below; scripts/check_r8_release.sh proves them against a real mapping file.

# Annotations are read at runtime (the WebView bridge looks up @JavascriptInterface
# on the methods); generic signatures and inner/enclosing info are read by the
# libraries' own reflection.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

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

# Shizuku instantiates the user service BY CLASS NAME (ComponentName(packageName,
# ShizukuInputService::class.java.name) in ShizukuMouseController) inside its own
# process, through the no-arg constructor, and the AIDL stub is bound by the
# Binder transaction codes of IShizukuInput. Renaming or stripping either would
# silently turn the system-pointer feature off.
-keep class xyz.mdhv.clackpad.ShizukuInputService { <init>(); }
-keep class xyz.mdhv.clackpad.IShizukuInput { *; }
-keep class xyz.mdhv.clackpad.IShizukuInput$Stub { *; }
-keep class xyz.mdhv.clackpad.IShizukuInput$Stub$Proxy { *; }

# JNI: the llama.cpp library binds Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_<name>
# by exact class and method name. (AGP's default rules keep native-method names too;
# this states it for the one class that matters and survives a change of defaults.)
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class xyz.mdhv.clackpad.llama.LlamaCppEngine { native <methods>; }

# The Application is named in the manifest (AGP keeps manifest components itself);
# repeated here because CrashRecovery installs its handler from it before anything
# else runs, so it is the one class that must never be stripped or renamed.
-keep class xyz.mdhv.clackpad.ClackpadApp { <init>(); }
