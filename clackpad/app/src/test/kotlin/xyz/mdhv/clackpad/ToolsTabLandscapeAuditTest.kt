package xyz.mdhv.clackpad

import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The type-scale audit ([ToolsTabAudit]) on the LANDSCAPE board — the panel is a short, wide strip (127 dp tall on a
 * 896 x 405 dp phone, 91 dp on a 640 x 360 dp one) with the side column at its left. Round 22 / item B: "audit the
 * landscape Tools Panel (all tabs) and fix cramped / clipped / overlapping layouts; no control under 44 dp in its short
 * dimension unless physically impossible". The 896 dp board is held to the portrait phone's floors (the du put BODY at
 * 16 sp there); the 640 dp phone's du are 0.71 of that board's, so BODY lands at 11.6 sp and the floors say so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabLandscapeAuditTest {

    @Before fun setUp() { MacroRecorder.discard(); resetMacroNamingStateForTest() }
    @After fun tearDown() { MacroRecorder.discard(); MacroRecorder.listener = null; resetMacroNamingStateForTest() }

    private fun audit(prefix: String, env: LandscapeAuditEnv) {
        val rows = ArrayList<ToolsTabAudit.Row>()
        val failures = ArrayList<String>()
        val dump = StringBuilder()
        for ((name, build) in ToolsTabAuditCases(env).cases()) {
            MacroRecorder.discard(); resetMacroNamingStateForTest()
            val built = build()
            val r = ToolsTabAudit.audit(built.fixture, built.case, env)
            rows += r.rows
            failures += r.failures
            dump.append("== ").append(name).append('\n').append(r.dump.joinToString("\n")).append('\n')
        }
        ToolsTabAudit.write("tabscale_$prefix.tsv", ToolsTabAudit.tsv(rows, env.pxPerSp))
        ToolsTabAudit.write("tabscale_${prefix}_runs.txt", dump.toString())
        assertTrue("${failures.size} findings on ${env.name} (${env.floorNote}):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `every tab obeys the scale on the 896 dp landscape board`() {
        audit("land896", LandscapeAuditEnv("land896", 14f, 11f, 11f, 44f, "896 x 405 dp xxhdpi: BODY 16.2 sp / LABEL 13.4 sp"))
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `every tab obeys the scale on a 640 dp landscape phone`() {
        audit("land640", LandscapeAuditEnv("land640", 9.5f, 9f, 9f, 30f, "640 x 360 dp xhdpi: the du are 0.4 px each, BODY is 11.6 sp, the Dictionary gloss 9.8 sp; a 91 dp tall body"))
    }
}
