package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An `insertText` action whose template is `**{{selection}}**`, tapped in the real Tools Panel of the real service with a
 * real EditText on the other end: the typed text must REPLACE the selection, and with no selection nothing may be typed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExtensionSelectionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val id = "com.example.marks"
    private val manifest = JSONObject("""{"schema":"clackpad-extension/1","id":"$id","name":"Marks","version":"1.0.0","author":"A","description":"d","minClackpad":1,
        "permissions":["typed:read"],"config":[{"key":"line","type":"text","label":"Line","default":"x"}],
        "contributes":{"action":[{"id":"bold","type":"insertText","template":"**{{selection}}**"},{"id":"line","type":"insertText","template":"{{config.line}}"}],
        "toolsTab":[{"id":"t","title":"Marks","icon":"M","ui":[{"type":"button","label":"Bold","action":"bold"},{"type":"button","label":"Line","action":"line"}]}]}}""")

    @After fun tearDown() = ExtensionRegistry.resetForTest()

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private inner class Field(text: String, from: Int, to: Int, line: String = "x") {
        val f: DeviceParityHarness.Fixture
        val edit: EditText
        init {
            ExtensionRegistry.resetForTest()
            File(app.filesDir, "extensions").deleteRecursively()
            val store = ExtensionStore.forContext(app)
            val pkg = ExtTestKit.readOk(ExtTestKit.zip("extension.json" to manifest.toString().toByteArray()))
            check(store.install(pkg, ExtSource.SIDELOAD, "sideloaded") is InstallOutcome.Installed)
            store.setEnabled(id, true)
            check(store.setConfig(id, "line", line))
            f = DeviceParityHarness.build()
            edit = EditText(f.service).apply { setText(text); setSelection(from, to) }
            val ic = requireNotNull(edit.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.app" }))
            InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(f.service, ic)
            DeviceParityHarness.openTab(f, "ext:$id:t")
            DeviceParityHarness.settle(f)
        }
        fun tap(label: String): String {
            texts(f.panel).first { it.text.toString() == label }.performClick()
            DeviceParityHarness.settle(f)
            return edit.text.toString()
        }
        fun says(res: Int) = texts(f.panel).any { it.text.toString() == app.getString(res) }
    }

    @Test fun `typed text replaces the selection`() {
        assertEquals("make this **bold** please", Field("make this bold please", 10, 14).tap("Bold"))
    }

    @Test fun `a selection made backwards is replaced too`() {
        assertEquals("**make** this", Field("make this", 4, 0).tap("Bold"))
    }

    @Test fun `spaces caught in the selection stay outside the marks`() {
        assertEquals("make **this** bold", Field("make this bold", 4, 10).tap("Bold"))
    }

    @Test fun `with nothing selected nothing is typed and the tab says to select`() {
        val x = Field("make this bold", 14, 14)
        assertEquals("make this bold", x.tap("Bold"))
        assertTrue(x.says(R.string.ext_msg_select_first))
    }

    @Test fun `a cleared option types nothing and does not delete the selection`() {
        assertEquals("keep me", Field("keep me", 0, 4, line = "").tap("Line"))
    }
}
