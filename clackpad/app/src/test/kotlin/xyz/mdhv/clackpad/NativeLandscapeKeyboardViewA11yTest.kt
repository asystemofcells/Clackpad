package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item9-a11y (landport twin) — [NativeLandscapeKeyboardView]'s own
 * `KeyGridNodeProvider`, the "small copy" [NativeKeyboardViewA11yTest]'s own
 * class doc calls out: same technique, narrower kind set ([LandportKey.Kind]
 * has only LETTER/BKSP/ENTER/SPACE — no PUNC/SYM/ADAPTIVE/TOOLS/CURSOR of
 * its own; katli's "⌘" TOOLS cell is a plain LETTER here instead, see
 * [NativeLandscapeKeyboardView]'s own `a11yLabelFor` doc).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewA11yTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onCursorClickShortcut(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onSpaceKey(prefix: String, tail: String): Boolean = false
        override fun onPlainSpaceCommitted(tail: String) {}
        override fun onEnterKey(): Boolean = false
        override fun onCalcTrigger(): Boolean = false
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private fun buildView(keyStyle: String = "soft"): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", keyStyle).putString("land_layout", "console")
            .putInt("longpress_ms", 400).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        // Landport defaults `shiftOn = true` (unlike portrait's SHIFT_OFF
        // default — see NativeLandscapeKeyboardView's own field doc); a
        // mid-sentence field start disarms it so every test below starts
        // from the same "a" (not "A") baseline the label logic actually
        // depends on, same as portrait's own convention.
        view.onFieldStart("Hello wor")
        return view to listener
    }

    private fun allNodes(view: NativeLandscapeKeyboardView): List<AccessibilityNodeInfo> {
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        return (0 until root.childCount).map { provider.createAccessibilityNodeInfo(it)!! }
    }

    private fun nodeFor(view: NativeLandscapeKeyboardView, description: String): Pair<Int, AccessibilityNodeInfo> {
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        for (id in 0 until root.childCount) {
            val info = provider.createAccessibilityNodeInfo(id)!!
            if (info.contentDescription == description) return id to info
        }
        throw AssertionError("no virtual node found with description \"$description\"")
    }

    @Test
    fun `the provider reports one node per key with non-empty descriptions and correct bounds`() {
        val (view, _) = buildView()

        val nodes = allNodes(view)
        assertTrue("expected at least one key node", nodes.isNotEmpty())
        for (n in nodes) {
            assertTrue(n.isClickable)
            assertEquals("android.widget.Button", n.className)
            assertTrue(!n.contentDescription.isNullOrEmpty())
        }

        val expected = view.letterKeyRectPxForTest('a')!!
        val (_, aNode) = nodeFor(view, "a")
        val bounds = Rect()
        aNode.getBoundsInParent(bounds)
        assertEquals(Math.round(expected.left), bounds.left)
        assertEquals(Math.round(expected.top), bounds.top)
        assertEquals(Math.round(expected.right), bounds.right)
        assertEquals(Math.round(expected.bottom), bounds.bottom)
    }

    @Test
    fun `ACTION_CLICK on the a node commits a through the listener`() {
        val (view, listener) = buildView()
        val provider = view.accessibilityNodeProvider!!
        val (id, _) = nodeFor(view, "a")

        val handled = provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)

        assertTrue(handled)
        assertEquals(listOf("a"), listener.chars)
    }

    @Test
    fun `ACTION_CLICK on space commits a plain space`() {
        val (view, listener) = buildView()
        val provider = view.accessibilityNodeProvider!!
        val (id, _) = nodeFor(view, "Space")

        provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)

        assertEquals(listOf(" "), listener.chars)
    }

    @Test
    fun `shift armed changes the a node's description to A`() {
        val (view, listener) = buildView()
        val (idBefore, nodeBefore) = nodeFor(view, "a")
        assertEquals("a", nodeBefore.contentDescription)

        view.onFieldStart("Hello. ") // arms auto-cap (sentence-end tail)
        assertTrue(view.shiftOnForTest)

        val provider = view.accessibilityNodeProvider!!
        val afterShift = provider.createAccessibilityNodeInfo(idBefore)!!
        assertEquals("A", afterShift.contentDescription)

        provider.performAction(idBefore, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(listOf("A"), listener.chars)
    }

    @Test
    fun `katli's tools cell is exposed with a descriptive Tools label`() {
        val (view, _) = buildView(keyStyle = "katli")

        val descriptions = allNodes(view).map { it.contentDescription.toString() }

        assertTrue("expected katli's mode-toggle cell exposed as \"Tools\", got $descriptions", descriptions.contains("Tools"))
        assertTrue(descriptions.contains("Backspace"))
        assertTrue(descriptions.contains("Space"))
    }
}
