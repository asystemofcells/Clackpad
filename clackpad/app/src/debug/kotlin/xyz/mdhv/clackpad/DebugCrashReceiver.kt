package xyz.mdhv.clackpad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * DEBUG BUILDS ONLY (src/debug; the release manifest has no such receiver). Crashes the app on purpose, one class of
 * death per `kind`, so docs/CRASH_RECOVERY_VERIFY.md can check each recovery path on a real phone:
 *
 *   adb shell am broadcast -a xyz.mdhv.clackpad.DEBUG_CRASH -n xyz.mdhv.clackpad.debug/xyz.mdhv.clackpad.DebugCrashReceiver --es kind main
 *
 * `kind` is one of [KINDS]; a boolean extra named like a kind (`--ez main true`) works too. Nothing here is reachable
 * from a normal build or from any app (the receiver is guarded by android.permission.DUMP).
 */
class DebugCrashReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val kind = DebugCrash.kindOf(intent) ?: return
        DebugCrash.trigger(kind, intent.getLongExtra("ms", DebugCrash.ANR_DEFAULT_MS))
    }

    companion object {
        const val ACTION = "xyz.mdhv.clackpad.DEBUG_CRASH"
    }
}

/** The crash classes, behind seams so a Robolectric test can drive them without really dying. */
object DebugCrash {
    val KINDS = listOf("main", "background", "ime", "native-abort", "anr", "oom-like")
    const val ANR_DEFAULT_MS = 70_000L

    /** Where the deaths go. Tests replace these; production uses the real thing. */
    @Volatile var raise: (Throwable) -> Unit = { throw it }
    @Volatile var signal: (Int) -> Unit = { Process.sendSignal(Process.myPid(), it) }
    @Volatile var sleep: (Long) -> Unit = { Thread.sleep(it) }
    @Volatile var spawn: (String, Runnable) -> Unit = { name, r -> Thread(r, name).start() }
    @Volatile var postMain: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) }

    fun kindOf(intent: Intent): String? =
        intent.getStringExtra("kind")?.takeIf { it in KINDS } ?: KINDS.firstOrNull { intent.getBooleanExtra(it, false) }

    fun trigger(kind: String, anrMs: Long = ANR_DEFAULT_MS) {
        when (kind) {
            // A plain uncaught exception on the main thread, straight out of the receiver.
            "main" -> raise(IllegalStateException("DEBUG_CRASH main: deliberate crash on the main thread"))
            // The same on a worker thread (the analytics collector, an extension's IO thread, a WebView bridge).
            "background" -> spawn("debug-crash-background", Runnable {
                raise(IllegalStateException("DEBUG_CRASH background: deliberate crash on a worker thread"))
            })
            // The keyboard runs in this process, so an IME crash is a main-thread crash while it is the active
            // keyboard; thrown from a posted runnable so it comes from the looper the IME's callbacks run on.
            "ime" -> postMain(Runnable {
                raise(IllegalStateException("DEBUG_CRASH ime: deliberate crash on the keyboard's main thread"))
            })
            // SIGABRT to ourselves: the platform's native crash handler records it (ApplicationExitInfo
            // REASON_CRASH_NATIVE); no JVM handler runs, so only the next-launch ExitInfo path can report it.
            "native-abort" -> signal(SIGABRT)
            // Blocks the main thread; touch the screen while it is frozen, then choose "Close app".
            "anr" -> postMain(Runnable { sleep(anrMs) })
            // A synthetic OutOfMemoryError (a real one would make the rest of the run unreliable).
            "oom-like" -> spawn("debug-crash-oom", Runnable {
                raise(OutOfMemoryError("DEBUG_CRASH oom-like: synthetic, no memory was exhausted"))
            })
        }
    }

    const val SIGABRT = 6
}
