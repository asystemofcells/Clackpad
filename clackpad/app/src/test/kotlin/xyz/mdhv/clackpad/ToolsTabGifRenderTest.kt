package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * TOOLS-PANEL GIF TAB PARITY — NATIVE RENDERER. Sibling to
 * [ToolsTabClipRenderTest] (same fake-host / Robolectric / gated-render
 * discipline) — opens the tools panel on the GIFs tab with a FAKE
 * [ToolsHost] returning six local GIF names (the SAME names
 * `scripts/tools_panel_ref_media.mjs --tab gif` stubs, so the two renders
 * are directly comparable region-by-region) and renders three states: the
 * default grid, the grid with the search box + mini keyboard open and a
 * query typed (exercising the online-search branch), and the fully-empty
 * state (no local GIFs, online search unavailable).
 *
 * The fake host's [ToolsHost.gifList] names point at files that don't
 * actually exist on disk in this test — [GifThumbnailLoader] resolves that
 * to "no drawable, draw the placeholder tile" (never throws), so every cell
 * renders as the plain grey `.cpgif-cell` background. That's an accepted,
 * documented mismatch against a real device (which has real GIF bytes to
 * decode) — this test is for RAIL / SEARCH BOX / MASONRY GEOMETRY parity,
 * not per-thumbnail pixels (same accepted-mismatch shape as
 * [ToolsTabStickersRenderTest]'s own doc for sticker thumbnails).
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`.
 *
 * OUTPUT PATH: `scratchpad/skin-parity/tools/gif/native/` — this wave's own
 * convention (distinct from [ToolsTabClipRenderTest]'s shared
 * `skin-parity/view` directory, which predates this file and is owned by
 * another agent's tab).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabGifRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/tools/gif/native"

        /** Matches `scripts/tools_panel_ref_media.mjs`'s `GIF_NAMES` exactly. */
        private val GIF_NAMES = listOf(
            "party_wave.gif", "thumbs_up.gif", "cat_typing.gif",
            "confetti.gif", "mind_blown.gif", "slow_clap.gif",
        )
    }

    private fun fakeHost(names: List<String>, onlineAllowed: Boolean): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun typeKey(ch: String) {}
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
        override fun gifList(): String = org.json.JSONArray(names).toString()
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
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = onlineAllowed,
        )
    }

    private fun renderOne(stem: String, names: List<String>, onlineAllowed: Boolean, outDir: File, prep: (GifTabView) -> Unit = {}) {
        ToolsTabGif.register()
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val context = RuntimeEnvironment.getApplication()

        val panel = NativeToolsPanel(context, fakeHost(names, onlineAllowed))
        panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("gif")

        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        (panel.getChildAt(0) as? GifTabView)?.let(prep)
        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, g.kbw, g.kbh)

        val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        panel.draw(canvas)

        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `render the GIF tab grid, search-open, and empty states`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        renderOne("tab_gif", GIF_NAMES, onlineAllowed = true, outDir = outDir)

        renderOne("tab_gif_search", GIF_NAMES, onlineAllowed = true, outDir = outDir) { view ->
            // Reach into the tab's own state via a real tap sequence rather
            // than reflection: tap the rail's search icon (top rail icon,
            // centred in the 152-wide rail, per RAIL_PAD_TOP/RAIL_ICON_SIZE),
            // then tap the search box to open the mini keyboard, then tap the
            // 'p' key so a query is present for the eyeball pass.
            tap(view, 76f, 79f) // rail search icon centre
            tap(view, 400f, 33f) // search box (searchOpen just became true)
            tap(view, 420f, 141f) // first mini-key row, roughly 'p'
        }

        // R5-9/10 — the real `img/empty_bowl.jpg` illustration decodes off
        // the UI thread (see GifTabView.ensureEmptyBowlLoading's own doc), so
        // a plain render here would only ever capture the "decode hasn't
        // landed yet" placeholder-disc frame; loadEmptyBowlSyncForTest
        // forces that SAME decode to run synchronously first so this PNG
        // shows the fixed steady state, not a race-dependent first frame.
        renderOne("tab_gif_empty", emptyList(), onlineAllowed = false, outDir = outDir) { view ->
            view.loadEmptyBowlSyncForTest()
        }
    }

    /** Dispatches a synthetic tap at design-unit ([duX],[duY]) — `scale=1f`
     *  in this test, so design units and px coincide. */
    private fun tap(view: GifTabView, duX: Float, duY: Float) {
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, duX, duY, 0)
        val up = android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, duX, duY, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle()
        up.recycle()
    }
}
