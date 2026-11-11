package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * item9-a11y — [NativeKeyboardView] (portrait) previously exposed only
 * VIEW-level accessibility (a single `contentDescription = "Clackpad
 * keyboard"` on the whole board, ~init doc); TalkBack could reach the board
 * at all but never announce or activate any individual key. This covers the
 * new `KeyGridNodeProvider` — one virtual node per live [PortraitKeyPlan.
 * KeySlot], same technique [NativeToolsPanel]'s own `ToolsPanelNodeProvider`
 * already uses for its nav tabs.
 *
 * `qualifiers = "w1637dp-h3000dp-mdpi"` + 1637px width is
 * [NativeKeyboardViewTest]'s own established recipe for `scale==1`/
 * `xOffset==0` (see that class's own doc) — with it, a key's DESIGN-unit
 * rect ([letterKeyRectForTest] etc) IS its virtual node's px bounds, no
 * conversion needed in the assertions below.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class NativeKeyboardViewA11yTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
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
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private fun buildView(configurePrefs: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
        configurePrefs(editor)
        editor.apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    private fun layoutView(view: View, widthPx: Int = 1637) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    /** Every live virtual node, in id (== [keys] index) order — [View.NO_ID]'s
     *  own root node's `childCount` is `keys.size` (one `addChild` per key,
     *  see `KeyGridNodeProvider.createAccessibilityNodeInfo`'s own root
     *  branch) plus the one shift node numbered right after the last key
     *  (the function row's shift tile, NativeKeyboardViewShiftLockTest), so
     *  ids `0 until childCount` cover every node with none skipped and none
     *  stale. */
    private fun allNodes(view: NativeKeyboardView): List<AccessibilityNodeInfo> {
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        return (0 until root.childCount).map { provider.createAccessibilityNodeInfo(it)!! }
    }

    private fun nodeFor(view: NativeKeyboardView, description: String): Pair<Int, AccessibilityNodeInfo> {
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        for (id in 0 until root.childCount) {
            val info = provider.createAccessibilityNodeInfo(id)!!
            if (info.contentDescription == description) return id to info
        }
        throw AssertionError("no virtual node found with description \"$description\"")
    }

    // ── one node per key, non-empty descriptions, correct bounds ──────────

    @Test
    fun `the provider reports one node per key with non-empty descriptions and correct bounds`() {
        val (view, _) = buildView()
        layoutView(view)

        val nodes = allNodes(view)
        assertTrue("expected at least one key node", nodes.isNotEmpty())
        for (n in nodes) {
            assertTrue("every key node must be clickable", n.isClickable)
            assertEquals("android.widget.Button", n.className)
            assertTrue(
                "every key node must carry a non-empty spoken label, got \"${n.contentDescription}\"",
                !n.contentDescription.isNullOrEmpty()
            )
        }

        // Spot check: the "a" letter key's node bounds must match its own
        // real DESIGN-unit rect (scale==1/xOffset==0 here, so no conversion).
        val aRect = view.letterKeyRectForTest('a')!!
        val (_, aNode) = nodeFor(view, "a")
        val bounds = Rect()
        aNode.getBoundsInParent(bounds)
        assertEquals(Math.round(aRect.left), bounds.left)
        assertEquals(Math.round(aRect.top), bounds.top)
        assertEquals(Math.round(aRect.right), bounds.right)
        assertEquals(Math.round(aRect.bottom), bounds.bottom)
    }

    // ── ACTION_CLICK fires the key exactly like a tap ──────────────────────

    @Test
    fun `ACTION_CLICK on the a node commits a through the listener`() {
        val (view, listener) = buildView()
        layoutView(view)
        val provider = view.accessibilityNodeProvider!!
        val (id, _) = nodeFor(view, "a")

        val handled = provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)

        assertTrue("ACTION_CLICK on a key node must be handled", handled)
        assertEquals(listOf("a"), listener.chars)
    }

    @Test
    fun `ACTION_CLICK on space commits a plain space`() {
        val (view, listener) = buildView()
        layoutView(view)
        val provider = view.accessibilityNodeProvider!!
        val (id, _) = nodeFor(view, "Space")

        provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)

        assertEquals(listOf(" "), listener.chars)
    }

    // ── shift armed flips the letter's label, uppercase ────────────────────

    @Test
    fun `shift armed changes the a node's description to A`() {
        val (view, listener) = buildView()
        layoutView(view)
        val (idBefore, nodeBefore) = nodeFor(view, "a")
        assertEquals("a", nodeBefore.contentDescription)

        view.onFieldStart() // arms shift ON on a blank field — see NativeKeyboardViewTest's own doc
        assertTrue(view.shiftArmedForTest)

        val provider = view.accessibilityNodeProvider!!
        val afterShift = provider.createAccessibilityNodeInfo(idBefore)!!
        assertEquals("A", afterShift.contentDescription)

        // And the click still commits through outputChar's own shift rule —
        // uppercase "A", not the raw glyph "a" the description shows before
        // arming shift.
        provider.performAction(idBefore, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(listOf("A"), listener.chars)
    }

    // ── katli's diamond lattice exposes its own alt-row keys ──────────────

    @Test
    fun `the katli lattice exposes its alt-row keys through the same provider`() {
        val (view, listener) = buildView { it.putString("key_style", "katli") }
        layoutView(view)

        val nodes = allNodes(view)
        val descriptions = nodes.map { it.contentDescription.toString() }

        // Row 1 (odd — an alt row): a PUNC cell, its literal character.
        assertTrue("expected the alt row's \"\$\" cell, got $descriptions", descriptions.contains("$"))
        // Row 3's alt-row-only CURSOR_LEFT / row 5's alt-row-only WORD_LEFT —
        // planDiamond's own three genuinely-new actions.
        assertTrue(descriptions.contains("Cursor left"))
        assertTrue(descriptions.contains("Word left"))
        // The three ordinary letter-row actions the lattice still reuses.
        assertTrue(descriptions.contains("Backspace"))
        assertTrue(descriptions.contains("Space"))
        assertTrue(descriptions.contains("Tools"))

        // And an alt-row PUNC cell still fires through the same ACTION_CLICK
        // path as an ordinary key.
        val provider = view.accessibilityNodeProvider!!
        val (id, _) = nodeFor(view, "$")
        provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(listOf("$"), listener.chars)
    }

    // ── explore-by-touch: hovering a point reports the key under it ───────

    @Test
    fun `hovering over the a key's centre focuses its virtual node`() {
        val (view, _) = buildView()
        layoutView(view)
        val rect = view.letterKeyRectForTest('a')!!
        val cx = rect.centerX()
        val cy = rect.centerY()

        val hover = android.view.MotionEvent.obtain(
            0L, 0L, android.view.MotionEvent.ACTION_HOVER_MOVE, cx, cy, 0
        )
        try {
            view.onHoverEvent(hover)
        } finally {
            hover.recycle()
        }

        val idx = view.hoveredKeyIndexForTest()
        assertNotNull(view.accessibilityNodeProvider)
        val provider = view.accessibilityNodeProvider!!
        val info = provider.createAccessibilityNodeInfo(idx)
        assertEquals("a", info?.contentDescription)
    }

    @Test
    fun `a stylus or mouse hover with accessibility off sends no event`() {
        // Sending an event with accessibility off throws IllegalStateException
        // ("Accessibility off. Did you forget to check that?"), here as on a device.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val prefs = activity.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val view = NativeKeyboardView(activity)
        view.applyPrefs(prefs)
        val root = FrameLayout(activity)
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        shadowOf(Looper.getMainLooper()).idle()
        val am = activity.getSystemService(AccessibilityManager::class.java)
        assertTrue(!am.isEnabled)
        val before = shadowOf(am).sentAccessibilityEvents.size

        val rect = view.letterKeyRectForTest('a')!!
        val hover = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_HOVER_ENTER, rect.centerX(), rect.centerY(), 0)
        hover.source = InputDevice.SOURCE_STYLUS
        try {
            view.dispatchGenericMotionEvent(hover)
        } finally {
            hover.recycle()
        }

        assertTrue("the hover landed on a key", view.hoveredKeyIndexForTest() >= 0)
        assertEquals(before, shadowOf(am).sentAccessibilityEvents.size)
    }
}
