package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the R8 keep rules for everything the app reaches by name, reflection or JNI. R8 is off by default for release, so
 * nothing else would notice these rotting until someone flipped `-Pclackpad.minify=true` on a release day.
 * scripts/check_r8_release.sh is the companion that proves the same rules against a real mapping.txt.
 */
class ProguardRulesTest {
    private val rules = File("proguard-rules.pro").readText()
    private val src = File("src/main/kotlin/xyz/mdhv/clackpad")
    private val allKt = src.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }

    private fun assertRule(fragment: String) =
        assertTrue("proguard-rules.pro must contain: $fragment", rules.replace(Regex("\\s+"), " ").contains(fragment))

    @Test fun `javascript interface members are kept by name`() {
        assertRule("-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }")
        assertRule("-keepattributes *Annotation*")
        // And the bridges really are annotated, so the rule has something to protect.
        assertTrue(allKt.contains("@JavascriptInterface"))
    }

    @Test fun `the shizuku user service and its AIDL stub are kept`() {
        assertRule("-keep class xyz.mdhv.clackpad.ShizukuInputService { <init>(); }")
        assertRule("-keep class xyz.mdhv.clackpad.IShizukuInput { *; }")
        assertRule("-keep class xyz.mdhv.clackpad.IShizukuInput\$Stub { *; }")
        assertTrue("ShizukuInputService is still looked up by class name", allKt.contains("ShizukuInputService::class.java.name"))
    }

    @Test fun `jni entry points are kept`() {
        assertRule("-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }")
        assertRule("-keep class xyz.mdhv.clackpad.llama.LlamaCppEngine { native <methods>; }")
        val engine = File("../llama-native/src/main/kotlin/xyz/mdhv/clackpad/llama/LlamaCppEngine.kt")
        assertTrue("the rule names the real JNI class", engine.exists() && engine.readText().contains("class LlamaCppEngine"))
    }

    @Test fun `the application class and missing protobuf markers are handled`() {
        assertRule("-keep class xyz.mdhv.clackpad.ClackpadApp { <init>(); }")
        for (c in listOf("Internal\$ProtoMethodMayReturnNull", "Internal\$ProtoNonnullApi", "ProtoField", "ProtoPresenceBits", "ProtoPresenceCheckedField"))
            assertRule("-dontwarn com.google.protobuf.$c")
    }

    @Test fun `every getIdentifier lookup is a drawable or mipmap that resources keep xml protects`() {
        val keep = File("src/main/res/raw/keep.xml").readText()
        assertTrue(keep.contains("@drawable/*") && keep.contains("@mipmap/*"))
        val types = Regex("""getIdentifier\(\s*[^,]+,\s*"(\w+)"""").findAll(allKt).map { it.groupValues[1] }.toSet()
        val uncovered = types - setOf("drawable", "mipmap")
        assertTrue("getIdentifier of $uncovered is not covered by res/raw/keep.xml: add it there", uncovered.isEmpty())
        assertTrue("there are getIdentifier call sites", types.isNotEmpty())
    }

    @Test fun `resource shrinking stays off until the keep file is trusted by a device pass`() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(Regex("""isShrinkResources\s*=\s*false""").containsMatchIn(gradle))
    }
}
