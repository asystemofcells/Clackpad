package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Debug builds use applicationIdSuffix ".debug", so the static launcher shortcuts need their own
 * targetPackage there. The debug source set overrides main's res/xml/shortcuts.xml; this pins that
 * the two files stay in step (same shortcutIds and targetClasses) and differ only in package.
 * Plain file reads, no Android needed.
 */
class ShortcutsDebugParityTest {

    private val root: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "NOTICE.md").isFile) dir = dir.parentFile
        requireNotNull(dir) { "repo root not found" }
    }

    private fun read(set: String) =
        File(root, "clackpad/app/src/$set/res/xml/shortcuts.xml").also { assertTrue("missing ${it.path}", it.isFile) }.readText()

    private fun attr(xml: String, name: String) =
        Regex("android:$name=\"([^\"]*)\"").findAll(xml).map { it.groupValues[1] }.toList()

    @Test fun `debug shortcuts mirror main with the debug package`() {
        val main = read("main")
        val debug = read("debug")
        assertTrue(attr(main, "shortcutId").isNotEmpty())
        assertEquals(attr(main, "shortcutId"), attr(debug, "shortcutId"))
        assertEquals(attr(main, "targetClass"), attr(debug, "targetClass"))
        assertTrue(attr(main, "targetPackage").all { it == "xyz.mdhv.clackpad" })
        assertTrue(attr(debug, "targetPackage").all { it == "xyz.mdhv.clackpad.debug" })
        assertEquals(attr(main, "targetPackage").size, attr(debug, "targetPackage").size)
    }
}
