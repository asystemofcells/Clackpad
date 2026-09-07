package xyz.mdhv.clackpad

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * STICKERS TAB PARITY — NATIVE RENDERER. Rasterises [NativeToolsPanel] open
 * on `"sticker"` (with [ToolsTabStickers] registered) at 1 design unit = 1px
 * on the fixed `KBW=1637` canvas, DEFAULT [PortraitGeometryInput] height —
 * same combo [NativeToolsPanelRenderTest] uses — so
 * `scripts/tools_panel_ref.mjs --tab sticker`'s browser screenshot of the
 * real `keyboard.html` grid can be diffed against this PNG region-by-region
 * (chips row, cell grid, search box).
 *
 * FAKE DATA: the fake [ToolsHost.stickerList] returns 12 sample names, one
 * (or more) per [StickerCatalog] bucket — see [SAMPLE_STICKER_NAMES] — so
 * every chip shows up. No real PNGs are decoded (there are none on disk in
 * this test's private [android.content.Context.getFilesDir]); every sticker
 * cell therefore falls back to the plain placeholder tile
 * ([StickerCellView]'s `bitmap == null` branch) — that is the deliberately
 * accepted approximation the task brief calls out ("no real PNGs needed —
 * draw placeholder tiles when decode fails"), not a rendering bug.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same mechanism as
 * [NativeToolsPanelRenderTest]/[SkinParityRenderTest].
 *
 * OUTPUT PATH: scratchpad, not `build/` — see [SkinParityRenderTest]'s own
 * doc for why (`build/skin-parity` is not actually git-ignored at the repo
 * root).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabStickersRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view"

        /** One name per [StickerCatalog] bucket (plus a second "Mine" name and
         *  a second Fauna name, so both the single- and multi-item cases show
         *  up in the grid), newest-first — matches the shape
         *  [ToolsHost.stickerList] promises ("newest first"). Mirrors the
         *  task brief's own "12 sample names" fixture. */
        val SAMPLE_STICKER_NAMES = listOf(
            "sticker_1738000300000.png", // Mine (sticker-editor save)
            "my_cat_meme.png", // Mine (user import)
            "default_flora_01-fern.png",
            "default_fauna_02-lanternfly.png",
            "default_fauna_01-owl.png",
            "default_bao_04-everyday-life_01-reading.png",
            "default_bao_03-affection-support_01-loving-heart.png",
            "default_bao_02-conversation_01-thinking.png",
            "default_bao_01-core-emotions_02-laughing-tears.png",
            "default_bao_01-core-emotions_01-happy.png",
            "default_bao_00-originals_02-thumbsup.png",
            "default_bao_00-originals_01-wave-hello.png",
        )

        /** ~12 real shipped PNGs, deliberately mixing Bao and Fauna, bundled as test
         *  resources (`src/test/resources/stickers_real/`) under their real
         *  [DefaultStickers.destName] names. */
        val REAL_SAMPLE_RESOURCES = listOf(
            "default_bao_00-originals_02-victory.png",
            "default_bao_01-core-emotions_01-delighted-grin.png",
            "default_bao_01-core-emotions_16-exhausted.png",
            "default_bao_02-conversation_11-shh.png",
            "default_bao_03-affection-support_13-peace.png",
            "default_bao_04-everyday-life_09-dancing.png",
            "default_fauna_01-leaf-footed-bug.png",
            "default_fauna_03-lanternfly.png",
            "default_fauna_06-shield-bug.png",
            "default_fauna_08-pink-frog.png",
            "default_fauna_09-bird-of-paradise.png",
            "default_fauna_10-deep-sea-drifter.png",
        )

        /** Same recursive walk as [DefaultStickers]'s private `listAssetsRecursively`,
         *  restricted to `.png` leaves — duplicated rather than exposed, since that
         *  function is `private` and this is a test-only concern. */
        private fun listPngsRecursively(assets: AssetManager, assetDir: String): List<String> {
            val out = mutableListOf<String>()
            fun walk(dir: String) {
                val names = assets.list(dir)?.sorted() ?: return
                for (name in names) {
                    val childPath = if (dir.isEmpty()) name else "$dir/$name"
                    val grandchildren = assets.list(childPath)
                    val isDir = !name.contains('.') && !grandchildren.isNullOrEmpty()
                    if (isDir) {
                        walk(childPath)
                    } else if (name.endsWith(".png")) {
                        out += childPath.removePrefix("$assetDir/")
                    }
                }
            }
            walk(assetDir)
            return out
        }

        /** Max of the alpha->[threshold] content bbox's width/height, in [pixels] (ARGB_8888,
         *  row-major, [w]x[h]) — 0 if every pixel is at or below [threshold]. */
        private fun maxAlphaContentExtent(pixels: IntArray, w: Int, h: Int, threshold: Int): Int {
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val a = (pixels[row + x] ushr 24) and 0xFF
                    if (a > threshold) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < 0) return 0
            return maxOf(maxX - minX + 1, maxY - minY + 1)
        }

        /** Size (px) of the largest 4-connected component of alpha->[threshold] pixels in
         *  [pixels] EXCLUDING the single largest one — i.e. the biggest stray fragment, 0 if
         *  there's at most one component at all. Plain iterative flood fill (no scipy on the
         *  JVM) over an explicit int-stack, sized for the worst case (every pixel queued once). */
        private fun biggestDisjointComponentPx(pixels: IntArray, w: Int, h: Int, threshold: Int): Int {
            val mask = BooleanArray(w * h) { (pixels[it] ushr 24) and 0xFF > threshold }
            val visited = BooleanArray(w * h)
            val stack = IntArray(w * h)
            val sizes = mutableListOf<Int>()
            for (start in 0 until w * h) {
                if (!mask[start] || visited[start]) continue
                var sp = 0
                stack[sp++] = start
                visited[start] = true
                var size = 0
                while (sp > 0) {
                    val idx = stack[--sp]
                    size++
                    val x = idx % w
                    val y = idx / w
                    if (x > 0) { val n = idx - 1; if (mask[n] && !visited[n]) { visited[n] = true; stack[sp++] = n } }
                    if (x < w - 1) { val n = idx + 1; if (mask[n] && !visited[n]) { visited[n] = true; stack[sp++] = n } }
                    if (y > 0) { val n = idx - w; if (mask[n] && !visited[n]) { visited[n] = true; stack[sp++] = n } }
                    if (y < h - 1) { val n = idx + w; if (mask[n] && !visited[n]) { visited[n] = true; stack[sp++] = n } }
                }
                sizes += size
            }
            if (sizes.size <= 1) return 0
            sizes.sortDescending()
            return sizes[1]
        }
    }

    /** A fake [ToolsHost] with no real behaviour beyond [stickerList] and
     *  [capabilities] — this test never asserts on [insertSticker]/[vibrate]
     *  calls, it only needs the tab to draw without throwing. [names]
     *  defaults to [SAMPLE_STICKER_NAMES] (the placeholder-only render); the
     *  real-artwork render passes [REAL_SAMPLE_RESOURCES] instead. */
    private fun fakeHost(names: List<String> = SAMPLE_STICKER_NAMES): ToolsHost = object : ToolsHost {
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
        override fun stickerList(): String =
            org.json.JSONArray(names).toString()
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
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    @Test
    fun `render the sticker tab grid`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        ToolsTabStickers.register()
        try {
            val g = PortraitLayout.compute(PortraitGeometryInput())
            val context = RuntimeEnvironment.getApplication()

            val panel = NativeToolsPanel(context, fakeHost())
            panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
            panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
            panel.setTheme(SkinTheme())
            panel.open(ToolsTabStickers.ID)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)

            // Flush the sticker-thumbnail loader's main-thread callbacks (the
            // "file missing -> placeholder" path resolves synchronously, but
            // still posts through a Handler — see StickerThumbnailLoader.load)
            // and Robolectric's default PAUSED main Looper otherwise leaves
            // that queued rather than run before we snapshot the frame.
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panel.draw(canvas)

            File(outDir, "tab_sticker.png").outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        }
    }

    /**
     * sticker-search-edittext-unusable — renders the tab with search OPENED
     * and a query already typed through [StickerTabView.tapSearchKeyForTest]
     * (the real [StickerMiniKeysView] tap path, not a shortcut into
     * [StickerTabState] directly), so the fix (a non-editable readout plus a
     * canvas-drawn mini keyboard, replacing the old unreachable `EditText`)
     * is visible in a rendered frame, not just asserted by
     * [ToolsTabStickersTest]. Same `panel.measure/layout` — mutate via
     * `getChildAt(0)` — `panel.measure/layout` again shape
     * [ToolsTabGifRenderTest]'s own search-state renders already use, since
     * opening search changes which children are `VISIBLE`.
     */
    @Test
    fun `render the sticker tab grid with search open`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        resetStickerTabStateForTest()
        NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        ToolsTabStickers.register()
        try {
            val g = PortraitLayout.compute(PortraitGeometryInput())
            val context = RuntimeEnvironment.getApplication()

            val panel = NativeToolsPanel(context, fakeHost())
            panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
            panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
            panel.setTheme(SkinTheme())
            panel.open(ToolsTabStickers.ID)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)

            val stickerView = panel.getChildAt(0) as StickerTabView
            stickerView.tapSearchToggleForTest()
            for (ch in "cat") stickerView.tapSearchKeyForTest(ch)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panel.draw(canvas)

            File(outDir, "tab_sticker_search_open.png").outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            // sticker-search-pushes-results-off-screen — SECOND iteration
            // (see [StickerTabView]'s own init doc for the full history: a
            // stack-above squeeze, then a cover-from-above overlay, neither
            // of which left a full tile row visible while searching). The
            // fix lays the search block IN-FLOW so it pushes the grid down
            // instead of covering it — asserted here geometrically (a tile
            // row rect sits fully below the search block AND fully inside
            // the tab's own body), not just by eyeballing the PNG above.
            assertTrue("expected the search block to be open/measured", stickerView.searchBlockRectForTest() != null)
            val searchRect = stickerView.searchBlockRectForTest()!!
            val tileRect = stickerView.firstStickerTileRectForTest()
            assertTrue("expected a visible sticker tile while searching \"cat\"", tileRect != null)
            val bodyBounds = android.graphics.RectF(0f, 0f, stickerView.width.toFloat(), stickerView.height.toFloat())
            assertTrue(
                "expected the tile row ($tileRect) to sit fully below the search block ($searchRect)",
                tileRect!!.top >= searchRect.bottom,
            )
            assertTrue(
                "expected the tile row ($tileRect) to lie fully inside the tab body ($bodyBounds)",
                bodyBounds.contains(tileRect),
            )
        } finally {
            NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
            resetStickerTabStateForTest()
        }
    }

    /**
     * item4-g (asset-level guard): the tab-rendering test above never decodes
     * real sticker artwork (every cell falls back to a placeholder, by
     * design — see the class doc), so an asset-level defect like item4-a's
     * neighbour fragments or item4-b's scale mismatch is invisible to CI.
     * This test decodes every real PNG bundled under `default_stickers/`
     * (the merged `stickers/android-assets/` sourceSet — see
     * build.gradle.kts:70) via the real [android.content.res.AssetManager]
     * and asserts, per file: (a) it's 512x512, (b) its alpha>8 content bbox's
     * longer side sits within `[TARGET-24, TARGET+2]` of the unified
     * TARGET=480 scale (item4-b), and (c) it has no connected component of
     * alpha>16 pixels that is both >=300px and disjoint from the largest
     * component (item4-a's stray-fragment guard) — found with a plain
     * iterative 4-connected flood fill over a [BooleanArray] (no scipy on
     * the JVM; at 512x512 x ~115 files this runs in well under a second).
     *
     * Deliberately NOT gated on `-Dskinparity`: unlike the pixel-diff render
     * tests, this is a correctness assertion — the whole point is that a
     * future re-cut that reintroduces either defect fails the *normal* unit
     * test run, not just an opt-in visual-parity pass.
     */
    @Test
    fun `every bundled sticker PNG is 512x512, unified-scale, and free of neighbour fragments`() {
        val context = RuntimeEnvironment.getApplication()
        val assetPaths = listPngsRecursively(context.assets, "default_stickers")
        assertTrue("expected the bundled default_stickers pack to contain PNGs", assetPaths.isNotEmpty())

        for (path in assetPaths) {
            val bmp = context.assets.open("default_stickers/$path").use { BitmapFactory.decodeStream(it) }
            requireNotNull(bmp) { "failed to decode default_stickers/$path" }

            assertEquals("$path: width", 512, bmp.width)
            assertEquals("$path: height", 512, bmp.height)

            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)

            val extent = maxAlphaContentExtent(pixels, bmp.width, bmp.height, threshold = 8)
            assertTrue(
                "$path: content extent $extent px is outside [456,482] (TARGET=480)",
                extent in 456..482,
            )

            val strayPx = biggestDisjointComponentPx(pixels, bmp.width, bmp.height, threshold = 16)
            assertTrue(
                "$path: has a $strayPx px fragment disjoint from the main artwork (item4-a regression)",
                strayPx < 300,
            )
        }
    }

    /**
     * item4-g (visual guard): the placeholder-only render above can't show a
     * PNG-level defect either. This copies [REAL_SAMPLE_RESOURCES] — real
     * shipped PNGs bundled as test resources under
     * `src/test/resources/stickers_real/`, deliberately mixing Bao and
     * Fauna — into `context.filesDir/stickers/` under their real
     * [DefaultStickers.destName] names, then renders the same tab through
     * [NativeToolsPanel] (this time with real bitmaps decoding, not
     * placeholders) to `tab_sticker_real.png` next to `tab_sticker.png`, so
     * both packs' cells can be eyeballed side by side at their true scale.
     */
    @Test
    fun `render the sticker tab grid with real bundled artwork`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()

        val context = RuntimeEnvironment.getApplication()
        val stickersDir = File(context.filesDir, "stickers").apply { mkdirs() }
        for (name in REAL_SAMPLE_RESOURCES) {
            val resource = javaClass.classLoader?.getResourceAsStream("stickers_real/$name")
            requireNotNull(resource) { "missing test resource stickers_real/$name" }
            resource.use { input -> File(stickersDir, name).outputStream().use { out -> input.copyTo(out) } }
        }

        NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        ToolsTabStickers.register()
        try {
            val g = PortraitLayout.compute(PortraitGeometryInput())

            val panel = NativeToolsPanel(context, fakeHost(REAL_SAMPLE_RESOURCES))
            panel.setGeometry(kbw = g.kbw, kbh = g.kbh, scale = 1f)
            panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
            panel.setTheme(SkinTheme())
            panel.open(ToolsTabStickers.ID)

            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbw, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(g.kbh, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, g.kbw, g.kbh)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            val bmp = Bitmap.createBitmap(g.kbw, g.kbh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            panel.draw(canvas)

            File(outDir, "tab_sticker_real.png").outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            NativeToolsPanel.unregisterTab(ToolsTabStickers.ID)
        }
    }
}
