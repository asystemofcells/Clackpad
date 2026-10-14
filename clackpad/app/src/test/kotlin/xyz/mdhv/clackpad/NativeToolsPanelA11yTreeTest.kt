package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityRecord
import org.robolectric.util.ReflectionHelpers

/**
 * TalkBack's view of the Tools Panel, mounted in a real Activity window: from
 * the panel's own node down to the open tab's view and on to that tab's
 * virtual nodes, with and without the nav, and explore-by-touch over the nav
 * and over the Recovery and Macros tabs' drawn controls.
 *
 * Robolectric's ShadowAccessibilityNodeInfo keeps a node's children as nodes
 * it obtained itself (the real child-id list stays empty), so a child is
 * identified by its source node id, read through the hidden getter; event
 * sources come from [ShadowAccessibilityRecord].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class NativeToolsPanelA11yTreeTest {

    private val prefs by lazy {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    }

    private inner class FakeHost(val entries: List<Pair<String, String>> = emptyList()) : ToolsHost {
        override fun recoveryHistory(): String {
            if (!RecoveryHelpers.recoveryEnabled(prefs.getString("recovery_window", "off"))) return "[]"
            return entries.joinToString(",", "[", "]") { (id, text) -> """{"id":"$id","text":"$text","at":1,"kind":"delete"}""" }
        }
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private lateinit var activity: Activity
    private lateinit var panel: NativeToolsPanel

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        MacroRecorder.discard()
        resetMacroNamingStateForTest()
        ToolsTabTransform.register()
        ToolsTabRecovery.register()
        ToolsTabMacro.register()
    }

    @After
    fun tearDown() {
        if (::activity.isInitialized) a11yManager().setEnabledForTest(false)
        MacroRecorder.discard()
        resetMacroNamingStateForTest()
    }

    private fun a11yManager() = activity.getSystemService(AccessibilityManager::class.java)

    private fun AccessibilityManager.setEnabledForTest(on: Boolean) = shadowOf(this).setEnabled(on)

    private fun mount(host: ToolsHost = FakeHost()) {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val w = activity.resources.displayMetrics.widthPixels
        panel = NativeToolsPanel(activity, host)
        panel.setGeometry(kbw = PortraitLayout.KBW, kbh = KBH, scale = w / PortraitLayout.KBW.toFloat())
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        val root = FrameLayout(activity)
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        // Robolectric never tells the window its app is visible, so every
        // view in it would report itself hidden to accessibility.
        ReflectionHelpers.callInstanceMethod<Any>(
            root.rootView.parent, "handleAppVisibility",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    private fun open(tab: String, suppressNav: Boolean): View {
        panel.open(tab, suppressNav)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        val tabView = panel.getChildAt(0)
        assertTrue("$tab laid out", tabView.width > 0 && tabView.height > 0)
        return tabView
    }

    // ── node identity (see the class doc) ────────────────────────────────

    private fun accessibilityViewId(v: View): Int = View::class.java.getMethod("getAccessibilityViewId").invoke(v) as Int

    /** (accessibility view id, virtual id) of [node]'s source; -1 for a real view. */
    private fun source(node: AccessibilityNodeInfo): Pair<Int, Int> {
        val id = AccessibilityNodeInfo::class.java.getMethod("getSourceNodeId").invoke(node) as Long
        return id.toInt() to (id shr 32).toInt()
    }

    private fun children(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        (0 until node.childCount).map { node.getChild(it)!! }

    /** Virtual ids of [view]'s own children in the tree, in order. */
    private fun virtualChildren(view: View): List<Int> {
        val root = view.createAccessibilityNodeInfo()
        val viewId = accessibilityViewId(view)
        return children(root).map(::source).filter { it.first == viewId && it.second != View.NO_ID }.map { it.second }
    }

    private fun virtualNode(view: View, description: String): Pair<Int, AccessibilityNodeInfo> {
        val provider = view.accessibilityNodeProvider!!
        for (id in virtualChildren(view)) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            if (info.contentDescription?.toString() == description) return id to info
        }
        throw AssertionError("no virtual node \"$description\" under ${view.javaClass.simpleName}")
    }

    // ── hover ────────────────────────────────────────────────────────────

    private val t0 = SystemClock.uptimeMillis()

    /** A touch-exploration hover at panel point ([x], [y]), through the panel's own dispatch. */
    private fun hover(action: Int, x: Float, y: Float) {
        val ev = MotionEvent.obtain(t0, t0, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        panel.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    /** The centre of [info]'s bounds in [view], in panel coordinates. */
    private fun centreInPanel(view: View, info: AccessibilityNodeInfo): Pair<Float, Float> {
        val r = Rect().also { info.getBoundsInParent(it) }
        return (view.left + r.exactCenterX()) to (view.top + r.exactCenterY())
    }

    /** Virtual ids of [view] that announced a hover enter since [from]. */
    private fun hoverEnters(view: View, from: Int): List<Int> =
        shadowOf(a11yManager()).sentAccessibilityEvents.drop(from)
            .filter { it.eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER }
            .map { Shadow.extract<ShadowAccessibilityRecord>(it) }
            .filter { it.sourceRoot === view }
            .map { it.virtualDescendantId }

    private fun sentCount() = shadowOf(a11yManager()).sentAccessibilityEvents.size

    // ── the tree ─────────────────────────────────────────────────────────

    private fun assertTabReachable(tab: String, suppressNav: Boolean, firstNode: String) {
        val tabView = open(tab, suppressNav)
        val what = "$tab, suppressNav=$suppressNav"

        val root = panel.createAccessibilityNodeInfo()
        assertNotNull("$what: the panel's node has a class", root.className)
        assertTrue("$what: the panel's node is visible", root.isVisibleToUser)
        assertFalse("$what: the panel's node is not a button", root.isClickable)
        assertFalse(what, AccessibilityAction.ACTION_CLICK in root.actionList)
        assertFalse("$what: the panel's node has bounds", Rect().also { root.getBoundsInScreen(it) }.isEmpty)

        val kids = children(root).map(::source)
        assertEquals(
            "$what: the open tab's view is one of the panel's children",
            1, kids.count { it == accessibilityViewId(tabView) to View.NO_ID },
        )
        val navNodes = kids.count { it.first == accessibilityViewId(panel) }
        assertEquals("$what: nav nodes", if (suppressNav) 0 else 1 + NativeToolsPanel.DEFAULT_FIXED_TABS.size, navNodes)
        assertTrue("$what: the tab's own node is visible", tabView.createAccessibilityNodeInfo().isVisibleToUser)

        val (_, node) = virtualNode(tabView, firstNode)
        assertTrue("$what: \"$firstNode\" is visible", node.isVisibleToUser)
        assertTrue("$what: \"$firstNode\" can take accessibility focus", AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS in node.actionList)
    }

    @Test
    fun `TalkBack reaches into the Transform, Recovery and Macros tabs with the nav shown and hidden`() {
        mount()
        for (suppressNav in listOf(false, true)) {
            assertTabReachable("xform", suppressNav, "UPPERCASE")
            assertTabReachable("recover", suppressNav, "Keep deleted text for 1 minute")
            assertTabReachable("macro", suppressNav, "Record new macro")
        }
    }

    @Test
    fun `the nav's Back and tabs are visible, focusable and named`() {
        mount()
        open("recover", suppressNav = false)
        val provider = panel.accessibilityNodeProvider
        val names = virtualChildren(panel).map { id -> provider.createAccessibilityNodeInfo(id)!! }
        assertEquals(listOf("Back", "Clipboard", "GIFs", "Symbols", "AI", "Stickers", "Voice", "Dictionary"), names.map { it.contentDescription.toString() })
        for (n in names) {
            assertTrue(n.contentDescription.toString(), n.isVisibleToUser)
            assertTrue(n.contentDescription.toString(), AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS in n.actionList)
        }

        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        val focused = provider.createAccessibilityNodeInfo(2)!!
        assertTrue(focused.isAccessibilityFocused)
        assertTrue(AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS in focused.actionList)
        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))
        assertFalse(provider.createAccessibilityNodeInfo(2)!!.isAccessibilityFocused)

        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals("gif", panel.currentTab)
    }

    @Test
    fun `focus on a nav tab that goes away is cleared, and the tab takes focus again`() {
        mount()
        open("recover", suppressNav = false)
        val provider = panel.accessibilityNodeProvider
        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))

        open("recover", suppressNav = true)
        assertNull("no nav node while the nav is hidden", provider.createAccessibilityNodeInfo(2))
        // What the framework does when focus moves on from a node that has gone.
        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))

        open("recover", suppressNav = false)
        assertFalse(provider.createAccessibilityNodeInfo(2)!!.isAccessibilityFocused)
        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
    }

    @Test
    fun `focus on a Recovery card the controls cover is cleared, and the card takes focus again`() {
        prefs.edit().putString("recovery_window", "60s").commit()
        mount(FakeHost(listOf("r1" to "first", "r2" to "second")))
        val tabView = open("recover", suppressNav = true)
        val provider = tabView.accessibilityNodeProvider!!
        assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))

        val (chipId, _) = virtualNode(tabView, "Text recovery settings, keeping deleted text for 1 minute")
        assertTrue(provider.performAction(chipId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertNull("the controls cover the cards", provider.createAccessibilityNodeInfo(0))
        assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))

        val (doneId, _) = virtualNode(tabView, "Done, back to recovered text")
        assertTrue(provider.performAction(doneId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertFalse(provider.createAccessibilityNodeInfo(0)!!.isAccessibilityFocused)
        assertTrue(provider.performAction(0, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
    }

    @Test
    fun `explore-by-touch over the nav lands on Back, and over the body reaches the tab`() {
        mount()
        val tabView = open("recover", suppressNav = false)
        a11yManager().setEnabledForTest(true)
        val back = Rect().also { panel.accessibilityNodeProvider.createAccessibilityNodeInfo(0)!!.getBoundsInParent(it) }
        val (bx, by) = back.exactCenterX() to back.exactCenterY()

        var mark = sentCount()
        hover(MotionEvent.ACTION_HOVER_ENTER, bx, by)
        assertEquals(listOf(0), hoverEnters(panel, mark))

        val (oneMinId, oneMin) = virtualNode(tabView, "Keep deleted text for 1 minute")
        val (x, y) = centreInPanel(tabView, oneMin)
        mark = sentCount()
        hover(MotionEvent.ACTION_HOVER_MOVE, x, y)
        assertEquals(listOf(oneMinId), hoverEnters(tabView, mark))
        assertTrue("the body hover is not taken by the nav", hoverEnters(panel, mark).isEmpty())
    }

    @Test
    fun `explore-by-touch lands on Recovery's cards and their delete buttons`() {
        prefs.edit().putString("recovery_window", "60s").commit()
        mount(FakeHost(listOf("r1" to "first", "r2" to "second")))
        val tabView = open("recover", suppressNav = true)
        a11yManager().setEnabledForTest(true)
        val provider = tabView.accessibilityNodeProvider!!

        for (id in listOf(0, 1)) {
            val node = provider.createAccessibilityNodeInfo(id)!!
            assertTrue("card node $id is visible", node.isVisibleToUser)
            val (x, y) = centreInPanel(tabView, node)
            val mark = sentCount()
            hover(MotionEvent.ACTION_HOVER_MOVE, x, y)
            assertEquals("hover over card node $id", listOf(id), hoverEnters(tabView, mark))
        }

        assertTrue(provider.performAction(1, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        assertTrue(provider.createAccessibilityNodeInfo(1)!!.isAccessibilityFocused)
        assertFalse(provider.createAccessibilityNodeInfo(0)!!.isAccessibilityFocused)
    }

    @Test
    fun `explore-by-touch lands on a saved macro's play and delete buttons`() {
        MacroStore(RuntimeEnvironment.getApplication()).save("Greeting", listOf(MacroMath.MacroStep("commitText", listOf("hi"))))
        mount()
        val tabView = open("macro", suppressNav = false)
        a11yManager().setEnabledForTest(true)

        for (name in listOf("Play Greeting", "Delete Greeting", "Record new macro")) {
            val (id, node) = virtualNode(tabView, name)
            val (x, y) = centreInPanel(tabView, node)
            val mark = sentCount()
            hover(MotionEvent.ACTION_HOVER_MOVE, x, y)
            assertEquals("hover over $name", listOf(id), hoverEnters(tabView, mark))
        }
    }

    @Test
    fun `hovering with accessibility off announces nothing`() {
        mount()
        val tabView = open("macro", suppressNav = false)
        val (_, node) = virtualNode(tabView, "Record new macro")
        val (x, y) = centreInPanel(tabView, node)
        val mark = sentCount()
        hover(MotionEvent.ACTION_HOVER_ENTER, x, y)
        hover(MotionEvent.ACTION_HOVER_MOVE, 2f, panel.height - 2f)
        hover(MotionEvent.ACTION_HOVER_EXIT, 2f, panel.height - 2f)
        assertEquals(mark, sentCount())
    }

    private companion object {
        /** Panel height, design units. */
        const val KBH = 1100
    }
}
