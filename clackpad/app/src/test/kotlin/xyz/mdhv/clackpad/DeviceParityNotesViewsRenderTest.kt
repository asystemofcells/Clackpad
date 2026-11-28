package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The three Notes views and the canvas settings sheet with ~12 linked sample notes, at phone density. Gated like
 * every device-parity render (`-Dskinparity=1`); writes `build/device-parity/notesviews_*.png`. The graph view's
 * WebView is not drawable here (scripts/notes_graph_check.mjs covers the page), so that shot is the native chrome.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityNotesViewsRenderTest {

    private val app get() = RuntimeEnvironment.getApplication()

    private fun seed(store: NoteStore) {
        var t = 1_790_000_000_000L
        fun n(body: String) = store.create(body, createdAt = t.also { t += 3_600_000L * 5 })
        n("# Lisbon trip\nFlights booked, hotel near the tram. See [[Packing list]] and [[Budget]]. #travel #2026")
        n("# Packing list\nPassport, charger, adapter, a good book. #travel")
        n("# Budget\nFlights 240, hotel 410, food 300. Back to [[Lisbon trip]]. #travel #money")
        n("# App idea: jot from anywhere\nA keyboard that saves a thought as a note, from any app. #idea #clackpad [[Graph of notes]]")
        n("# Graph of notes\nLinks and tags draw the graph by themselves. #idea")
        n("# Canvas board\nPost-its and pages on an infinite board; drag, pinch, double-tap to add. #idea [[App idea: jot from anywhere]]")
        n("# Reading list\nThe Overstory, Piranesi, Braiding Sweetgrass.\n\nFinish one before buying another.")
        n("# Groceries\nmilk, eggs, lemons, coffee beans, oat milk #home")
        n("# Work plan\nShip the build, review the PRs, write the release notes. #work [[Groceries]]")
        n("# Standup\nBlocked on the signing key; ask ops. #work")
        n("# Sourdough\nFeed the starter twice a day, 1:2:2 ratio. #home #food")
        n("# Gift ideas\nA fountain pen, linen napkins, a plant for Sam. #money")
    }

    private fun drawActivity(a: Activity, name: String) {
        val dm = app.resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun drawView(v: View, w: Int, name: String) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888)
        Canvas(bmp).also { it.drawColor(0xFF000000.toInt()) }.let { v.draw(it) }
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun render(prefix: String) {
        NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively()
        app.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val store = NoteStore.forContext(app)
        seed(store)

        drawActivity(Robolectric.buildActivity(NotesActivity::class.java).setup().visible().get(), "${prefix}_notesviews_list.png")

        // Canvas: pick a few non-default looks so the shot shows the styles, then board variants.
        NotesActivity.saveView(app, NotesView.CANVAS)
        val ids = store.list().sortedBy { it.created }.map { it.id }
        val first = store.loadCanvas().let { CanvasReconcile.apply(it, store.list()).first }
        val styled = first.cards.toMutableMap()
        styled[ids[1]] = styled.getValue(ids[1]).copy(style = CardStyle.PAGE, w = CardStyle.PAGE.w, h = CardStyle.PAGE.h)
        styled[ids[6]] = styled.getValue(ids[6]).copy(style = CardStyle.PAGE, w = CardStyle.PAGE.w, h = CardStyle.PAGE.h)
        styled[ids[2]] = styled.getValue(ids[2]).copy(color = CanvasPalette.POSTIT[1])
        styled[ids[3]] = styled.getValue(ids[3]).copy(color = CanvasPalette.POSTIT[2])
        styled[ids[4]] = styled.getValue(ids[4]).copy(color = CanvasPalette.POSTIT[3])
        styled[ids[7]] = styled.getValue(ids[7]).copy(color = CanvasPalette.POSTIT[5])
        for (bg in listOf(BoardBg.DARK, BoardBg.PAPER, BoardBg.GRID, BoardBg.DOTS)) {
            store.saveCanvas(first.copy(cards = styled, config = first.config.copy(bg = bg), camera = CanvasCamera()))
            val a = Robolectric.buildActivity(NotesActivity::class.java).setup().visible().get()
            drawActivity(a, "${prefix}_notesviews_canvas_${bg.key}.png")
        }
        // Zoomed in and zoomed out.
        store.saveCanvas(first.copy(cards = styled, config = first.config.copy(bg = BoardBg.DOTS)))
        val a = Robolectric.buildActivity(NotesActivity::class.java).setup().visible().get()
        val cv = findCanvas(a)
        cv.cameraForTest(CanvasCamera(-120f, -120f, 1.6f)); drawActivity(a, "${prefix}_notesviews_canvas_zoomed_in.png")
        cv.cameraForTest(CanvasCamera(60f, 300f, 0.28f)); drawActivity(a, "${prefix}_notesviews_canvas_zoomed_out.png")

        // The settings sheet.
        val sheet = NoteCanvasSheet.build(app, CanvasConfig(BoardBg.GRID, CanvasPalette.CREAM, 0), object : NoteCanvasSheet.Callbacks {
            override fun onConfig(config: CanvasConfig) {}
            override fun onFitAll() {}
            override fun onShowAll() {}
        })
        drawView(sheet, app.resources.displayMetrics.widthPixels, "${prefix}_notesviews_sheet.png")

        // The graph screen's native chrome (the WebView itself cannot be drawn in Robolectric).
        NotesActivity.saveView(app, NotesView.GRAPH)
        drawActivity(Robolectric.buildActivity(NotesGraphActivity::class.java).setup().visible().get(), "${prefix}_notesviews_graph_chrome.png")
        NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively()
    }

    private fun findCanvas(a: Activity): NoteCanvasView {
        fun walk(v: View): NoteCanvasView? {
            if (v is NoteCanvasView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return walk(a.window.decorView)!!
    }

    @Test
    fun `render the Notes views at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the Notes views at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
