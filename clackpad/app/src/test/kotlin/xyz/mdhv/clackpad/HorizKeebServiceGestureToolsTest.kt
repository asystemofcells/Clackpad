package xyz.mdhv.clackpad

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "tools" gesture binding used to fall straight into
 * [HorizKeebService.nativeComingSoon] — a leftover from before the tools
 * panel existed — even though the "emoji" binding right above it (item4-c)
 * was already fixed to route through [HorizKeebService.handleNativeToolsToken].
 * `"tools"` is the same token [NativeFunctionRow]'s own tools key sends via
 * [NativeKeyboardListener.onToken], so a gesture bound to "Open tools" must
 * open the SAME panel a tap on that key does, not toast "coming soon".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceGestureToolsTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun getPrivateField(service: HorizKeebService, name: String): Any? {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(service)
    }

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(service, value)
    }

    private fun performGestureAction(service: HorizKeebService, action: String) {
        val method = HorizKeebService::class.java.getDeclaredMethod("performGestureAction", String::class.java)
        method.isAccessible = true
        method.invoke(service, action)
    }

    /** Installs a real [NativeToolsPanel] the same way
     *  [HorizKeebService.ensureToolsPanel] does (host + registration), minus
     *  the container reparenting this test has no need of, so
     *  [HorizKeebService.handleNativeToolsToken] has a real panel to open
     *  instead of its "isn't available" toast. */
    private fun installToolsPanel(service: HorizKeebService): NativeToolsPanel {
        ToolsTabs.registerAll()
        val toolsHost = getPrivateField(service, "toolsHost") as ToolsHost
        val panel = NativeToolsPanel(service, toolsHost)
        setPrivateField(service, "toolsPanel", panel)
        return panel
    }

    @Test
    fun `a gesture bound to tools opens the native tools panel`() {
        val service = newService()
        val panel = installToolsPanel(service)
        assertEquals("sanity: the panel starts closed", View.GONE, panel.visibility)

        performGestureAction(service, "tools")

        assertEquals(
            "the 'tools' gesture must open the real panel, not toast 'coming soon'",
            View.VISIBLE,
            panel.visibility,
        )
    }

    private fun tapToken(service: HorizKeebService, token: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod("handleNativeToolsToken", String::class.java)
        m.isAccessible = true
        m.invoke(service, token)
    }

    @Test
    fun `both arrows of the landscape mode switcher open a tab`() {
        for ((token, tab) in listOf("landport_mode_next" to ToolsTabEmoji.ID, "landport_mode_prev" to ToolsTabGif.ID)) {
            val service = newService()
            val panel = installToolsPanel(service)
            tapToken(service, token)
            assertEquals("$token must open the panel", View.VISIBLE, panel.visibility)
            assertEquals(tab, panel.currentTab)
        }
    }
}
