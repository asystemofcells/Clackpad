package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Behavioural (non-render) coverage for [NativeKeyboardView]'s [commit]-path
 * bookkeeping, driven through [NativeKeyboardView.commitForTest] — the same
 * seam-by-convention [NativeLandscapeKeyboardViewTest] already uses for its
 * landport twin. This file is currently just the autospacecomma-not-ported
 * regression; portrait's own commit() otherwise has no behavioural JVM
 * coverage (only the gated skin-parity render tests exercise it visually).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeKeyboardViewTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    /** autospacecomma-not-ported: keyboard.html's autoSpaceComma (:9088-9092)
     *  auto-inserts a trailing space right after a comma commits (the
     *  isPunc branch, :9964) — "one,two" becomes "one, two" without
     *  reaching for the spacebar. This board's port had no equivalent. */
    @Test
    fun `a comma auto-inserts a trailing space`() {
        val (view, listener) = buildView()
        "one".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.commitForTest(",", breaksWord = true)
        "two".forEach { view.commitForTest(it.toString(), breaksWord = false) }

        assertEquals(listOf("o", "n", "e", ",", " ", "t", "w", "o"), listener.chars)
    }

    /** keyboard.html adds the auto-space after EVERY literal comma commit,
     *  including back-to-back commas — its own `typedBuffer.endsWith(', ')`
     *  guard can never actually match right after appending a single ','
     *  (the just-appended char is always ',' itself, never the trailing
     *  space the guard checks for), so two commas in a row get two spaces,
     *  not one. Pinning that (odd but faithful) parity rather than a
     *  plausible-sounding dedupe this port must NOT invent. */
    @Test
    fun `back-to-back commas each get their own trailing space`() {
        val (view, listener) = buildView()
        view.commitForTest(",", breaksWord = true)
        view.commitForTest(",", breaksWord = true)

        assertEquals(listOf(",", " ", ",", " "), listener.chars)
    }
}
