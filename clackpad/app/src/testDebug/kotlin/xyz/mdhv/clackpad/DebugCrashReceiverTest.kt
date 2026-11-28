package xyz.mdhv.clackpad

import android.content.Intent
import android.content.pm.PackageManager
import com.asystemofcells.crashrecovery.CrashRecovery
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The debug-only crash trigger (src/debug). Lives in src/testDebug so it only compiles where the receiver does: the
 * release build has neither. Drives the real receiver with each `kind`, with the death itself behind seams.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DebugCrashReceiverTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var original: Thread.UncaughtExceptionHandler? = null
    private val raised = ArrayList<Pair<String, Throwable>>()
    private val signals = ArrayList<Int>()
    private val slept = ArrayList<Long>()

    @Before fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        CrashRecovery.clear(app); CrashRecovery.clearHistory(app); CrashRecovery.clearStreak(app)
        DebugCrash.raise = { raised += Thread.currentThread().name to it }
        DebugCrash.signal = { signals += it }
        DebugCrash.sleep = { slept += it }
        DebugCrash.spawn = { name, r -> Thread(r, name).also { it.start(); it.join(5_000) } }
        DebugCrash.postMain = { it.run() }
    }

    @After fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        DebugCrash.raise = { throw it }
        DebugCrash.signal = { android.os.Process.sendSignal(android.os.Process.myPid(), it) }
        DebugCrash.sleep = { Thread.sleep(it) }
        DebugCrash.spawn = { name, r -> Thread(r, name).start() }
        DebugCrash.postMain = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
    }

    private fun send(vararg extras: Pair<String, Any>, action: String = DebugCrashReceiver.ACTION) {
        val i = Intent(action)
        for ((k, v) in extras) when (v) { is String -> i.putExtra(k, v); is Boolean -> i.putExtra(k, v); is Long -> i.putExtra(k, v) }
        DebugCrashReceiver().onReceive(app, i)
    }

    @Test fun `main raises an exception on the calling (main) thread`() {
        send("kind" to "main")
        assertEquals(1, raised.size); assertTrue(raised[0].second is IllegalStateException)
        assertTrue(raised[0].second.message!!.startsWith("DEBUG_CRASH main"))
    }

    @Test fun `background raises on a named worker thread, not the caller`() {
        send("kind" to "background")
        assertEquals("debug-crash-background", raised.single().first)
    }

    @Test fun `ime raises from a runnable posted to the main looper`() {
        send("kind" to "ime")
        assertTrue(raised.single().second.message!!.startsWith("DEBUG_CRASH ime"))
    }

    @Test fun `native-abort sends SIGABRT to the process and raises nothing`() {
        send("kind" to "native-abort")
        assertEquals(listOf(6), signals); assertTrue(raised.isEmpty())
    }

    @Test fun `anr blocks the main thread for the requested time, 70 seconds by default`() {
        send("kind" to "anr"); send("kind" to "anr", "ms" to 15_000L)
        assertEquals(listOf(70_000L, 15_000L), slept); assertTrue(raised.isEmpty())
    }

    @Test fun `oom-like raises an OutOfMemoryError on a worker thread`() {
        send("kind" to "oom-like")
        val (thread, t) = raised.single()
        assertEquals("debug-crash-oom", thread); assertTrue(t is OutOfMemoryError)
    }

    @Test fun `a boolean extra named like a kind works too`() {
        send("background" to true)
        assertEquals("debug-crash-background", raised.single().first)
    }

    @Test fun `an unknown kind, a missing kind and a foreign action do nothing`() {
        send("kind" to "format-the-disk"); send(); send("kind" to "main", action = "some.other.ACTION")
        assertTrue(raised.isEmpty() && signals.isEmpty() && slept.isEmpty())
    }

    @Test fun `with the production seams a main crash really throws`() {
        DebugCrash.raise = { throw it }
        var thrown: Throwable? = null
        try { send("kind" to "main") } catch (t: Throwable) { thrown = t }
        assertTrue(thrown is IllegalStateException)
    }

    @Test fun `each kind, driven through the real handler, leaves a recoverable report on disk`() {
        DebugCrash.raise = { Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), it) }
        for (k in listOf("main", "background", "ime", "oom-like")) {
            CrashRecovery.clear(app)
            send("kind" to k)
            val p = CrashRecovery.pending(app)!!
            assertTrue("$k: ${p.headline}", p.headline.contains("DEBUG_CRASH"))
        }
    }

    @Test fun `the receiver is registered in this debug build, exported, and guarded by the DUMP permission`() {
        val infos = app.packageManager.queryBroadcastReceivers(Intent(DebugCrashReceiver.ACTION), PackageManager.GET_META_DATA)
        val ri = infos.single { it.activityInfo.name == DebugCrashReceiver::class.java.name }
        assertTrue(ri.activityInfo.exported)
        assertEquals("android.permission.DUMP", ri.activityInfo.permission)
    }

    @Test fun `the main manifest, which is the release manifest, has no trace of the receiver`() {
        val main = File("src/main/AndroidManifest.xml").readText()
        assertFalse(main.contains("DEBUG_CRASH")); assertFalse(main.contains("DebugCrashReceiver"))
        assertTrue(File("src/debug/AndroidManifest.xml").readText().contains("DebugCrashReceiver"))
        assertFalse("not in main sources either", File("src/main/kotlin/xyz/mdhv/clackpad").walkTopDown().any { it.isFile && it.readText().contains("DEBUG_CRASH") })
        assertNull(File("src/release").takeIf { it.exists() && File(it, "AndroidManifest.xml").readText().contains("DEBUG_CRASH") })
    }
}
