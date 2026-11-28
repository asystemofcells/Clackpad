package xyz.mdhv.clackpad

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * RUNTIME CONTAINMENT for OPTIONAL keyboard features (docs/ROBUSTNESS.md, "Runtime containment").
 *
 * A throw from an optional surface (the frets, an extension's tab, the theme overlay, the analytics hooks, GIF/sticker
 * thumbnails) must degrade that feature, never the keyboard. [guard] runs the block and, on any throw, logs it, counts
 * it and, after [LIMIT] failures, trips that feature's kill switch for the rest of the process: later calls return
 * the fallback without running the block. One failure is tolerated because a single bad frame or one racing registry
 * read is not proof the feature is broken; three is.
 *
 * NOT for the core typing/commit path. That code keeps its exceptions so the crash-recovery handler sees them: a
 * swallowed throw there could silently drop or duplicate the user's text.
 */
object Containment {
    enum class Feature { FRETS, EXTENSION_TAB, THEME_OVERLAY, ANALYTICS, THUMBNAILS, NUMPAD, KEYMAP,
        /** The kit-drawn chart grid on the Analytics screen; when off the screen draws its native tiles. */
        ANALYTICS_VIZ }

    const val LIMIT = 3

    private val failures = ConcurrentHashMap<Feature, AtomicInteger>()
    private val tripped = ConcurrentHashMap<Feature, Boolean>()

    fun isDisabled(f: Feature): Boolean = tripped.containsKey(f)
    fun failureCount(f: Feature): Int = failures[f]?.get() ?: 0

    /** Runs [block] for [f]; [fallback] if the feature is off or the block throws. */
    inline fun <T> guard(f: Feature, fallback: T, block: () -> T): T = guardOr(f, { fallback }, block)

    /** Like [guard] with a lazily computed fallback (for results that depend on the failed call's inputs). */
    inline fun <T> guardOr(f: Feature, fallback: () -> T, block: () -> T): T {
        if (isDisabled(f)) return fallback()
        return try { block() } catch (t: Exception) {
            record(f, t); fallback()
        } catch (t: OutOfMemoryError) {
            record(f, t); fallback()
        }
    }

    fun record(f: Feature, t: Throwable) {
        val n = failures.getOrPut(f) { AtomicInteger() }.incrementAndGet()
        if (n >= LIMIT && tripped.putIfAbsent(f, true) == null) {
            runCatching { android.util.Log.e("Clackpad", "Containment: ${f.name} switched off for this session", t) }
        } else {
            runCatching { android.util.Log.w("Clackpad", "Containment: ${f.name} failed ($n/$LIMIT)", t) }
        }
    }

    /** Test seam, and what a fresh process does by construction. */
    fun resetForTest() { failures.clear(); tripped.clear() }
}
