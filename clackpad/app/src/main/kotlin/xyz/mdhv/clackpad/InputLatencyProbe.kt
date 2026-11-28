package xyz.mdhv.clackpad

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject

/**
 * Pure math for turning a bag of latency samples into the handful of numbers
 * anyone actually wants to look at (p50/p90/p95/max, plus the count). Kept
 * free of any Android dependency so it can run under plain JUnit — see
 * LatencyStatsTest.
 */
object LatencyStats {

    /** One summarized view of a sample set. */
    data class Stats(val count: Int, val p50: Long, val p90: Long, val p95: Long, val max: Long) {
        fun toJson(): JSONObject = JSONObject()
            .put("count", count)
            .put("p50", p50)
            .put("p90", p90)
            .put("p95", p95)
            .put("max", max)
    }

    /**
     * Nearest-rank percentile over [samples] (need not be pre-sorted). [p] is
     * 0..100. Empty input returns 0. This is the conventional
     * "ceil(p/100 * n)"-th smallest value, 1-indexed and clamped into range —
     * e.g. p50 of {1,2,3,4} is 2; p95 of 100 sorted samples is the 95th one.
     */
    fun percentile(samples: List<Long>, p: Double): Long {
        if (samples.isEmpty()) return 0L
        val sorted = samples.sorted()
        val rank = Math.ceil((p / 100.0) * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /** Summarize [samples] into count/p50/p90/p95/max. Empty input -> all zeros. */
    fun summarize(samples: List<Long>): Stats {
        if (samples.isEmpty()) return Stats(0, 0, 0, 0, 0)
        return Stats(
            count = samples.size,
            p50 = percentile(samples, 50.0),
            p90 = percentile(samples, 90.0),
            p95 = percentile(samples, 95.0),
            max = samples.max()
        )
    }
}

/**
 * On-device input-latency probe. Two engines ("native" and "webview") each
 * feed a "commit" ring buffer (touch-down -> character committed into the
 * InputConnection) and a "draw" ring buffer (touch-down -> next frame drawn;
 * native only, see [onFrameDrawn]'s doc).
 *
 * Every public entry point is deliberately exception-free from the caller's
 * point of view: this is instrumentation bolted onto hot paths (every
 * keystroke), and a probe that can crash the keyboard is worse than no probe.
 */
object InputLatencyProbe {

    private const val PREF_STATS = "input_latency_stats"
    private const val PREF_SINCE = "input_latency_since"
    private const val RING_CAPACITY = 500
    private const val IGNORE_ABOVE_MS = 2000L
    private const val LOG_EVERY = 25

    private class RingBuffer(capacity: Int) {
        private val buf = LongArray(capacity)
        private var count = 0
        private var next = 0

        @Synchronized
        fun add(value: Long) {
            buf[next] = value
            next = (next + 1) % buf.size
            if (count < buf.size) count++
        }

        @Synchronized
        fun snapshot(): List<Long> {
            val out = ArrayList<Long>(count)
            for (i in 0 until count) out.add(buf[(next - count + i + buf.size) % buf.size])
            return out
        }
    }

    private val lastDownMs = HashMap<String, Long>()
    private val commitBuffers = HashMap<String, RingBuffer>()
    private val drawBuffers = HashMap<String, RingBuffer>()
    private var totalSamples = 0L

    // Stashed by the first persist(prefs) call (see the service's
    // onFinishInputView/onDestroy hooks) so the every-25-samples path below
    // can write without every call site having to pass prefs through. Until
    // a first persist() happens, periodic points still log (see
    // maybeLogAndPersist) but have nothing to write into.
    @Volatile private var attachedPrefs: SharedPreferences? = null
    @Volatile private var sinceMs: Long = 0L

    private fun commitBuffer(engine: String): RingBuffer =
        synchronized(commitBuffers) { commitBuffers.getOrPut(engine) { RingBuffer(RING_CAPACITY) } }

    private fun drawBuffer(engine: String): RingBuffer =
        synchronized(drawBuffers) { drawBuffers.getOrPut(engine) { RingBuffer(RING_CAPACITY) } }

    /** Remember the most recent ACTION_DOWN uptime for [engine] ("native" | "webview"). */
    @JvmStatic
    fun onTouchDown(engine: String, eventUptimeMs: Long) {
        synchronized(lastDownMs) { lastDownMs[engine] = eventUptimeMs }
    }

    /**
     * A character was committed into the InputConnection for [engine]. Samples
     * the elapsed time since the last recorded touch-down for that engine.
     * Silently ignored when there's no matching down, or when the gap is
     * absurd (> 2s — almost certainly a stale down unrelated to this commit,
     * e.g. a suggestion tap or long-press repeat far removed from any DOWN).
     */
    @JvmStatic
    fun onCommit(engine: String) {
        sample(engine, commitBuffer(engine), "commit")
    }

    /**
     * A frame containing [engine]'s keyboard was drawn. Samples elapsed time
     * since the last touch-down, same ignore rules as [onCommit]. Kept in a
     * separate ("draw") buffer since it measures a different span. Not
     * meaningful for the WebView engine (its compositor draw isn't observable
     * from here) — callers should simply not call this for "webview".
     */
    @JvmStatic
    fun onFrameDrawn(engine: String) {
        sample(engine, drawBuffer(engine), "draw")
    }

    private fun sample(engine: String, buffer: RingBuffer, kind: String) {
        val down = synchronized(lastDownMs) { lastDownMs[engine] } ?: return
        val elapsed = SystemClock.uptimeMillis() - down
        if (elapsed < 0 || elapsed > IGNORE_ABOVE_MS) return
        buffer.add(elapsed)
        totalSamples++
        if (totalSamples % LOG_EVERY == 0L) {
            val stats = LatencyStats.summarize(buffer.snapshot())
            Log.i("Clackpad", "latency $engine.$kind p50=${stats.p50} p95=${stats.p95} n=${stats.count}")
            attachedPrefs?.let { writeSnapshot(it) }
        }
    }

    /** One summarized [LatencyStats.Stats] per "<engine>.<kind>" key. */
    fun snapshot(): Map<String, LatencyStats.Stats> {
        val out = LinkedHashMap<String, LatencyStats.Stats>()
        val engines = synchronized(commitBuffers) { commitBuffers.keys.toSet() } +
            synchronized(drawBuffers) { drawBuffers.keys.toSet() }
        for (engine in engines.sorted()) {
            if (synchronized(commitBuffers) { commitBuffers.containsKey(engine) }) {
                out["$engine.commit"] = LatencyStats.summarize(commitBuffer(engine).snapshot())
            }
            if (synchronized(drawBuffers) { drawBuffers.containsKey(engine) }) {
                out["$engine.draw"] = LatencyStats.summarize(drawBuffer(engine).snapshot())
            }
        }
        return out
    }

    /**
     * Write the current [snapshot] as JSON under pref key "input_latency_stats"
     * (SettingsActivity's readout reads exactly this shape — see its own doc),
     * and stamp/keep "input_latency_since" (epoch-ms of the first persist
     * since the last [reset]). Called on demand by the service's teardown
     * hooks (onFinishInputView, onDestroy), and also stashes [prefs] so the
     * every-25-samples path in [sample] can keep writing without needing a
     * SharedPreferences on every hot-path call. Exception-free: a failed
     * write just means the Settings readout stays stale, never a crash.
     */
    @JvmStatic
    fun persist(prefs: SharedPreferences) {
        attachedPrefs = prefs
        writeSnapshot(prefs)
    }

    private fun writeSnapshot(prefs: SharedPreferences) {
        runCatching {
            val obj = JSONObject()
            for ((key, stats) in snapshot()) obj.put(key, stats.toJson())
            if (sinceMs == 0L) {
                sinceMs = prefs.getLong(PREF_SINCE, 0L).takeIf { it != 0L } ?: System.currentTimeMillis()
            }
            prefs.edit()
                .putString(PREF_STATS, obj.toString())
                .putLong(PREF_SINCE, sinceMs)
                .apply()
        }.onFailure { Log.e("Clackpad", "InputLatencyProbe.persist failed", it) }
    }

    /** Clear all in-memory samples and the persisted pref state. */
    @JvmStatic
    fun reset(prefs: SharedPreferences) {
        synchronized(lastDownMs) { lastDownMs.clear() }
        synchronized(commitBuffers) { commitBuffers.clear() }
        synchronized(drawBuffers) { drawBuffers.clear() }
        totalSamples = 0L
        sinceMs = 0L
        runCatching {
            prefs.edit().remove(PREF_STATS).remove(PREF_SINCE).apply()
        }.onFailure { Log.e("Clackpad", "InputLatencyProbe.reset failed", it) }
    }
}
