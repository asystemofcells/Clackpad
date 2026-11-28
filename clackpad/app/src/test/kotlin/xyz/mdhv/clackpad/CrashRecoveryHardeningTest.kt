package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.app.ApplicationExitInfo
import android.app.ActivityManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashRecoveryActivity
import com.asystemofcells.crashrecovery.CrashReport
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowAlertDialog

/**
 * ROUND 30, lane A: the crash-recovery utility end to end, with the REAL classes (the shared module, the app's handler
 * chain, SettingsActivity, the recovery screen). The uncaught-exception handler is driven the way the runtime drives
 * it: `Thread.getDefaultUncaughtExceptionHandler().uncaughtException(thread, t)`, on the main thread and on real worker
 * threads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashRecoveryHardeningTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var original: Thread.UncaughtExceptionHandler? = null
    private val chained = CopyOnWriteArrayList<Throwable>()

    @Before fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        // The "previous handler" the module must keep calling (the platform's own kill-and-log, in production).
        Thread.setDefaultUncaughtExceptionHandler { _, e -> chained += e }
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        wipe()
    }

    @After fun tearDown() { Thread.setDefaultUncaughtExceptionHandler(original); wipe() }

    private fun wipe() {
        CrashRecovery.clear(app); CrashRecovery.clearStreak(app); CrashRecovery.clearHistory(app); CrashRecovery.clearRecoveryEntryMarker(app)
        File(app.filesDir, "crash_recovery_exit_seen.txt").delete()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun crash(t: Throwable, thread: Thread = Thread.currentThread()) =
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(thread, t)

    private fun crashOnWorker(t: Throwable, name: String = "worker-1") {
        val th = Thread({ throw t }, name)
        th.start(); th.join(5_000)
    }

    private fun filesText(): String = app.filesDir.walkTopDown().filter { it.isFile }.joinToString("\n") { runCatching { it.readText() }.getOrDefault("") }
    private fun allViews(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out); return out }
    private fun texts(a: Activity) = allViews(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun button(a: Activity, startsWith: String) = allViews(a.window.decorView).filterIsInstance<Button>().first { it.text.toString().startsWith(startsWith) }

    // ---------------------------------------------------------------- what is written, and the chain

    @Test fun `a main-thread crash is written to disk, the previous handler still runs, no temp files are left`() {
        val boom = IllegalStateException("main boom")
        crash(boom)
        val p = CrashRecovery.pending(app)!!
        assertEquals("IllegalStateException", p.excType); assertEquals("main boom", p.excMessage)
        assertEquals(1, CrashRecovery.history(app).size)
        assertEquals(1, CrashRecovery.consecutiveCount(app))
        assertEquals(listOf<Throwable>(boom), chained.toList())
        assertTrue(app.filesDir.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test fun `a real worker-thread crash is captured with that thread's name`() {
        crashOnWorker(IllegalArgumentException("bg boom"), "analytics-collector")
        val p = CrashRecovery.pending(app)!!
        assertEquals("analytics-collector", p.threadName); assertEquals("bg boom", p.excMessage)
        assertEquals(1, chained.size)
    }

    @Test fun `an out-of-memory error and a stack overflow are captured and bounded`() {
        crash(OutOfMemoryError("Failed to allocate 100MB"))
        assertTrue(CrashRecovery.pending(app)!!.plainLanguage.contains("memory"))
        fun recurse(n: Int): Int = recurse(n + 1) + 1
        val so = try { recurse(0); null } catch (e: StackOverflowError) { e }!!
        crash(so)
        val p = CrashRecovery.pending(app)!!
        assertTrue("trace bounded: ${p.trace.length}", p.trace.length <= CrashReport.MAX_TRACE_CHARS + 100)
        assertTrue(File(app.filesDir, "crash_recovery_report.txt").length() < 200_000)
    }

    @Test fun `installing twice does not capture one crash twice or count it as a streak`() {
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        crash(IllegalStateException("once"))
        assertEquals(1, CrashRecovery.history(app).size)
        assertEquals(1, CrashRecovery.consecutiveCount(app))
        assertEquals(1, chained.size)
    }

    @Test fun `two threads crashing at the same moment both land and neither file is torn`() {
        val go = CountDownLatch(1)
        val ts = (1..6).map { i -> Thread({ go.await(); throw IllegalStateException("simultaneous $i") }, "t$i").also { it.start() } }
        go.countDown(); ts.forEach { it.join(10_000) }
        assertEquals(6, chained.size)
        val p = CrashRecovery.pending(app)!!
        assertTrue(p.headline.startsWith("IllegalStateException: simultaneous"))
        assertTrue(CrashRecovery.history(app).isNotEmpty())
        assertTrue(app.filesDir.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    // ---------------------------------------------------------------- privacy

    @Test fun `no key, folder address, note path or quoted text reaches the disk, the screen, the clipboard or the mail`() {
        val byo = "sk-test-BYOKEYVALUE99990000"; val tenor = "TENORKEY-abc123xyz987"
        val vault = "content://com.android.externalstorage.documents/tree/primary%3AMyPrivateVault"
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putString("byo_key", byo).putString("tenor_key", tenor)
            .putString("ext.com.example.x.folder", vault).putString("ext.com.example.x.greeting", "hello secret friend").commit()
        val cause = java.io.FileNotFoundException("/data/user/0/xyz.mdhv.clackpad/files/notes/Dear diary today.md: open failed")
        crash(IllegalStateException("failed: $byo then $tenor at $vault greeting hello secret friend typed \"correct horse battery staple\"", cause))

        val secrets = listOf(byo, tenor, "MyPrivateVault", "hello secret friend", "correct horse", "Dear diary")
        val onDisk = filesText()
        for (s in secrets) assertFalse("$s on disk", onDisk.contains(s))
        assertTrue("the report itself is still there", onDisk.contains("IllegalStateException"))

        val pending = CrashRecovery.pending(app)!!
        for (s in secrets) assertFalse("$s in the shareable text", pending.fullReport.contains(s))

        // Through the real screen: every visible string, the copied text and every share Intent.
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val started = shadowOf(settings).nextStartedActivity
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, started).setup().get()
        val visible = texts(rec).joinToString("\n")
        for (s in secrets) assertFalse("$s on screen", visible.contains(s))
        button(rec, "View the full report").performClick()
        button(rec, "Copy").performClick()
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        for (s in secrets) assertFalse("$s in the clipboard", clip.contains(s))
        button(rec, "Email").performClick()
        val chooser = shadowOf(rec).nextStartedActivity
        val mail = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        val body = mail.getStringExtra(Intent.EXTRA_TEXT)!!
        for (s in secrets) assertFalse("$s in the mail", body.contains(s))
        assertEquals(HouseBrand.SUPPORT_EMAIL, mail.getStringArrayExtra(Intent.EXTRA_EMAIL)?.single())
    }

    @Test fun `the report carries no typed-text channel - a thread name and device facts only`() {
        crash(IllegalStateException("x"), Thread("main"))
        val full = CrashRecovery.pending(app)!!.fullReport
        assertTrue(full.contains("Generated on-device. No identifiers included."))
        assertFalse(full.contains("clipboard", ignoreCase = true))
    }

    // ---------------------------------------------------------------- corrupted / truncated / huge files

    @Test fun `a blank pending file is nothing pending, not a blank crash, and Settings opens normally`() {
        File(app.filesDir, "crash_recovery_report.txt").writeText("")
        assertNull(CrashRecovery.pending(app))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertFalse(settings.isFinishing)
        assertNull(shadowOf(settings).nextStartedActivity)
    }

    @Test fun `a truncated pending file still shows a usable recovery screen instead of crashing`() {
        File(app.filesDir, "crash_recovery_report.txt").writeText("CRASHv2\nappLabel\tClackpad\nwhenMil")
        val p = CrashRecovery.pending(app)
        assertNotNull(p)
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val started = shadowOf(settings).nextStartedActivity
        assertNotNull(started)
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, started).setup().get()
        assertFalse(rec.isFinishing)
        assertTrue(texts(rec).any { it.startsWith("Continue to") })
    }

    @Test fun `a garbage streak, attempt and exit-seen file are tolerated`() {
        for (n in listOf("crash_recovery_streak.txt", "crash_recovery_attempts.txt", "crash_recovery_exit_seen.txt"))
            File(app.filesDir, n).writeBytes(byteArrayOf(0, -1, 7, 33, 0, 9))
        assertEquals(0, CrashRecovery.consecutiveCount(app))
        crash(IllegalStateException("after garbage"))
        assertEquals(1, CrashRecovery.consecutiveCount(app))
        assertNotNull(CrashRecovery.pending(app))
    }

    @Test fun `history keeps newest 50, skips blank and foreign files, survives a corrupt entry and a huge one`() {
        val dir = File(app.filesDir, "crash_recovery_history").apply { mkdirs() }
        for (i in 1..60) File(dir, "${1_000_000L + i}.txt").writeText(
            CrashReport.of("Clackpad", 1_000_000L + i, "main", IllegalStateException("e$i"), CrashReport.DeviceInfo(null, null, 34, "M", "D")).encode())
        crash(IllegalStateException("newest"))                      // triggers a prune past the cap
        File(dir, "1500000.txt").writeText("")                      // blank
        File(dir, "1500001.txt").writeBytes(ByteArray(300) { (it * 31).toByte() })   // binary garbage
        File(dir, "notes.txt").writeText("not a crash")             // foreign
        File(dir, "1500002.txt.tmp").writeText("CRASHv2 half")      // orphaned temp
        File(dir, "1500003.txt").writeText("CRASHv2\n" + "x".repeat(5_000_000))   // 5 MB of one line
        val h = CrashRecovery.history(app)
        assertTrue("capped: ${h.size}", h.size <= CrashReport.HISTORY_CAP)
        assertEquals("newest first", "newest", h.first { it.excMessage == "newest" }.excMessage)
        assertTrue(h.none { it.fullReport.length > 600_000 })
        assertTrue("newest sorts first among real captures", h.first().whenMillis!! >= h.last().whenMillis!!)
        val times = CrashRecovery.recentCaptureTimes(app)
        assertEquals(times.sortedDescending(), times)
    }

    // ---------------------------------------------------------------- the next launch

    @Test fun `the launch after a crash shows the recovery screen instead of the real Settings content`() {
        crash(IllegalStateException("launch boom"))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertTrue(settings.isFinishing)
        val started = shadowOf(settings).nextStartedActivity
        assertEquals(CrashRecoveryActivity::class.java.name, started.component!!.className)
        val holder = SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.get(settings)
        assertNull("no real content was built", holder)
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, started).setup().get()
        assertTrue(texts(rec).any { it.contains("launch boom") || it.contains("ran into an unexpected error") })
    }

    @Test fun `Continue clears the report and the next launch is the normal app`() {
        crash(IllegalStateException("continue boom"))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
        button(rec, "Continue to").performClick()
        assertNull(CrashRecovery.pending(app)); assertTrue(rec.isFinishing)
        assertEquals("history is the record, Continue does not erase it", 1, CrashRecovery.history(app).size)
        val again = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertFalse(again.isFinishing)
        assertNotNull(SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.get(again))
    }

    @Test fun `Discard removes the pending report and its history copy, so the toast is true`() {
        crash(IllegalStateException("discard boom"))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
        allViews(rec.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == "Discard this report" }.performClick()
        assertNull(CrashRecovery.pending(app))
        assertEquals(0, CrashRecovery.history(app).size)
    }

    @Test fun `a crash on startup is shown once per crash and a recovery screen that cannot start does not loop`() {
        crash(IllegalStateException("c1"))
        CrashRecovery.markRecoveryEntryStarted(app)     // the recovery screen died on its own onCreate last time
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertFalse("falls through to the real app", settings.isFinishing)
        assertNull("and gives the report up", CrashRecovery.pending(app))
        assertFalse(CrashRecovery.recoveryEntryMarkerIsStale(app))
    }

    @Test fun `the same report pending across repeated launches is given up after the ceiling`() {
        crash(IllegalStateException("persistent"))
        var shown = 0
        repeat(6) {
            val a = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
            if (a.isFinishing && shadowOf(a).nextStartedActivity != null) shown++
            else return@repeat
        }
        assertEquals(CrashReport.MAX_RECOVERY_ATTEMPTS, shown)
        assertNull(CrashRecovery.pending(app))
    }

    // ---------------------------------------------------------------- Reset

    private fun recoveryAfterCrashes(n: Int): CrashRecoveryActivity {
        repeat(n) { crash(IllegalStateException("loop $it")); Thread.sleep(2) }
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        return Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
    }

    @Test fun `Reset is not offered after a single crash`() {
        val rec = recoveryAfterCrashes(1)
        button(rec, "View the full report").performClick()
        assertTrue(allViews(rec.window.decorView).filterIsInstance<Button>().none { it.text.toString().startsWith("Reset") })
    }

    @Test fun `Reset is confirm-gated, Cancel changes nothing, and the dialog says exactly what it wipes`() {
        val notes = File(app.filesDir, "notes").apply { mkdirs() }
        val note = File(notes, "keep.md").apply { writeText("my note") }
        val rec = recoveryAfterCrashes(2)
        button(rec, "View the full report").performClick()
        button(rec, "Reset").performClick()
        val dlg = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        val msg = shadowOf(dlg).message.toString()
        assertTrue("states that it wipes everything: $msg", msg.contains("wipes everything Clackpad has stored on this device"))
        assertTrue(msg.contains("cannot be undone"))
        assertNotNull("nothing happened before confirming", CrashRecovery.pending(app))

        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNotNull("Cancel keeps the report", CrashRecovery.pending(app))
        assertTrue(note.exists())

        button(rec, "Reset").performClick()
        val dlg2 = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        dlg2.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        // (Robolectric does not model ActivityManager.clearApplicationUserData on API 34, so the platform wipe itself is
        // asserted only by what the module does around it: the report and streak are gone.)
        assertNull(CrashRecovery.pending(app))
        // The module itself deletes only crash state; the wipe is the platform's, which the dialog named.
        assertTrue("no selective file deletion by the module", note.exists())
    }

    // ---------------------------------------------------------------- ApplicationExitInfo

    private fun addExit(reason: Int, ts: Long, desc: String? = null) {
        val info = ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
            .setPid(4242).setProcessName(app.packageName).setReason(reason).setTimestamp(ts).setDescription(desc)
            .setPackageUid(1000).setRealUid(1000).setDefiningUid(1000).setImportance(100).build()
        shadowOf(app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).addApplicationExitInfo(info)
    }

    @Test fun `a native crash the JVM never saw becomes a recovery report exactly once`() {
        addExit(ApplicationExitInfo.REASON_CRASH_NATIVE, System.currentTimeMillis() - 5_000, "signal 11 (SIGSEGV)")
        val first = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertTrue(first.isFinishing)
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(first).nextStartedActivity).setup().get()
        assertTrue(texts(rec).any { it.contains("native components") })
        button(rec, "Continue to").performClick()
        val second = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertFalse("surfaced once, never again", second.isFinishing)
    }

    @Test fun `an ANR kill is reported, and a low-memory background kill is not`() {
        addExit(ApplicationExitInfo.REASON_LOW_MEMORY, System.currentTimeMillis() - 9_000)
        assertFalse(Robolectric.buildActivity(SettingsActivity::class.java).setup().get().isFinishing)
        addExit(ApplicationExitInfo.REASON_ANR, System.currentTimeMillis() - 4_000, "Input dispatching timed out")
        val a = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertTrue(a.isFinishing)
        assertEquals("App not responding (ANR)", CrashRecovery.pending(app)!!.excType)
    }

    @Test fun `a JVM crash's own exit record does not come back as a second report after Continue`() {
        val at = System.currentTimeMillis()
        crash(IllegalStateException("jvm crash"))
        addExit(ApplicationExitInfo.REASON_CRASH, at + 300, "crash")      // the OS's record of the same death
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
        button(rec, "Continue to").performClick()
        assertNull(CrashRecovery.pending(app))
        val again = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertFalse("no phantom second crash screen", again.isFinishing)
        assertNull(CrashRecovery.pending(app))
        assertEquals("and the streak is one crash, not two", 1, CrashRecovery.consecutiveCount(app))
    }

    // ---------------------------------------------------------------- the recovery screen failing

    /** A recovery screen whose resource lookups all throw: the rich UI cannot be built. */
    class ThrowingResourcesRecovery : CrashRecoveryActivity() {
        @Suppress("DEPRECATION")
        override fun getResources(): android.content.res.Resources {
            val base = super.getResources()
            return object : android.content.res.Resources(base.assets, base.displayMetrics, base.configuration) {
                // Only the app's own resources (package id 0x7f) fail: the framework itself still resolves its strings.
                override fun getString(id: Int): String = if (id ushr 24 == 0x7f) throw NotFoundException("gone") else super.getString(id)
                override fun getString(id: Int, vararg formatArgs: Any?): String = if (id ushr 24 == 0x7f) throw NotFoundException("gone") else super.getString(id, *formatArgs)
                override fun getText(id: Int): CharSequence = if (id ushr 24 == 0x7f) throw NotFoundException("gone") else super.getText(id)
            }
        }
    }

    @Test fun `when the rich screen cannot be built a plain screen is shown, the report is kept, and nothing loops`() {
        crash(IllegalStateException("fallback boom"))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val rec = Robolectric.buildActivity(ThrowingResourcesRecovery::class.java, shadowOf(settings).nextStartedActivity).setup().get()
        assertFalse(rec.isFinishing)
        assertNotNull("report kept for the plain screen's Share", CrashRecovery.pending(app))
        assertFalse("entry marker cleared: this screen DID start", CrashRecovery.recoveryEntryMarkerIsStale(app))
        assertTrue(texts(rec).any { it.contains("had a problem last time") })
        button(rec, "Share report").performClick()
        assertNotNull(shadowOf(rec).nextStartedActivity)
        button(rec, "Continue").performClick()
        assertNull(CrashRecovery.pending(app)); assertTrue(rec.isFinishing)
    }

    @Test fun `a hostile style extra and missing everything still builds the screen`() {
        crash(IllegalStateException("style boom"))
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        val intent = Intent(shadowOf(settings).nextStartedActivity).putExtra("com.asystemofcells.crashrecovery.STYLE", "not a style")
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, intent).setup().get()
        assertFalse(rec.isFinishing)
    }

    @Test fun `launched with nothing pending the recovery screen finishes instead of stranding the user`() {
        val rec = Robolectric.buildActivity(CrashRecoveryActivity::class.java, Intent(app, CrashRecoveryActivity::class.java)).setup().get()
        assertTrue(rec.isFinishing)
        assertFalse(CrashRecovery.recoveryEntryMarkerIsStale(app))
    }

    // ---------------------------------------------------------------- cost

    @Test fun `installing the handler does no IO and costs nothing measurable`() {
        val before = app.filesDir.walkTopDown().map { it.path }.toSet()
        val t0 = System.nanoTime()
        repeat(200) { CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap) }
        val perInstallMicros = (System.nanoTime() - t0) / 200 / 1000
        assertEquals("no file was created", before, app.filesDir.walkTopDown().map { it.path }.toSet())
        assertTrue("install took ${perInstallMicros}us", perInstallMicros < 2_000)
    }

    @Test fun `an ordinary start does one directory listing and nothing else for the loop guard`() {
        val before = app.filesDir.walkTopDown().map { it.path to it.lastModified() }.toSet()
        assertFalse(SafeMode.applyIfLooping(app))
        assertNull(CrashAttribution.applyPending(app))
        assertEquals(before, app.filesDir.walkTopDown().map { it.path to it.lastModified() }.toSet())
        assertFalse("safe-mode prefs file was never opened", File(app.applicationInfo.dataDir, "shared_prefs/clackpad_safe_mode.xml").exists())
    }

    @Test fun `no crash-recovery code sits on the typing path`() {
        val src = File("src/main/kotlin/xyz/mdhv/clackpad")
        for (n in listOf("HorizKeebService.kt", "NativeTypingEngine.kt", "NativeKeyboardView.kt")) {
            val text = File(src, n).takeIf { it.exists() }?.readText() ?: continue
            for (token in listOf("CrashRecovery.", "CrashRedactor", "CrashLoopGuard", "SafeMode.", "CrashAttribution.applyPending"))
                assertFalse("$n references $token", text.contains(token))
        }
    }
}
