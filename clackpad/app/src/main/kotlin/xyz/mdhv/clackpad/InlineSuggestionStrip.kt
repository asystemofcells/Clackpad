package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.widget.LinearLayout

/**
 * Horizontal strip of Android 11+ inline-autofill chips (each an
 * `android.widget.inline.InlineContentView`, already inflated by androidx.autofill —
 * see [HorizKeebService.onInlineSuggestionsResponse]), laid as an overlay directly
 * over the native keyboard's suggestion-ribbon band.
 *
 * WHY THIS EXISTS: without an IME accepting inline suggestions
 * ([android.inputmethodservice.InputMethodService.onCreateInlineSuggestionsRequest]
 * returning non-null), Android renders autofill's own floating dropdown ON TOP OF
 * the keyboard window instead — the reported "stuck rounded rectangle" showing a
 * contact name that never goes away on its own. Accepting inline suggestions and
 * rendering the chips ourselves, inside our own ribbon, is the fix; this view is
 * just where those chips live.
 *
 * GONE whenever there is nothing to show ([setChips] with an empty list, or
 * [clear]) — so with no active autofill offer it never sits in front of (or
 * intercepts touches meant for) the word-completion ribbon underneath it, and
 * that ribbon keeps working exactly as it did before this existed.
 *
 * Deliberately dumb: this class knows nothing about autofill, InlinePresentationSpec,
 * or InlineSuggestionsRequest/Response — all of that (building the request, inflating
 * each InlineSuggestion into a View, sizing/theming the chip) is HorizKeebService's
 * job, same "view reports/receives, host owns every side effect" split as
 * [NativeKeyboardListener]. This is purely a positioned, auto-hiding container.
 */
class InlineSuggestionStrip @JvmOverloads constructor(
    context: Context
) : LinearLayout(context) {

    init {
        orientation = HORIZONTAL
        visibility = View.GONE
        // Never eats a touch that would otherwise reach the ribbon/keys beneath
        // it — its only children are the platform-provided chip views, which
        // handle their own input.
        isClickable = false
        isFocusable = false
    }

    /** Replace whatever chips are currently showing with [views] (already
     *  inflated, already correctly sized `InlineContentView`s). Passing an
     *  empty list is exactly [clear]. */
    fun setChips(views: List<View>) {
        removeAllViews()
        for (v in views) addView(v)
        visibility = if (views.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Drop every chip and hide. Called on every field/keyboard transition
     *  that makes whatever was showing stale — see every call site in
     *  [HorizKeebService] (field start/finish, the user typing a character,
     *  the panel/trackpad taking over the keyboard). */
    fun clear() = setChips(emptyList())
}

/**
 * Pure sizing math for the inline-autofill chip spec built in
 * [HorizKeebService.onCreateInlineSuggestionsRequest] — pulled out of that
 * method (which cannot run outside Robolectric: it touches `resources`,
 * `prefs()`, [NativeKeyboardView], and the real `androidx.autofill`/platform
 * inline-suggestion classes) so the actual arithmetic has a plain-JVM,
 * Android-free unit test, same discipline as [WordPrefixRules] in
 * NativeKeyboardView.kt.
 */
object InlineChipSizing {
    /** A chip narrower than 2x the ribbon's own height reads as a sliver, not
     *  a legible label — this is the floor width [InlinePresentationSpec]'s
     *  `minSize` is built from. */
    fun minWidthPx(heightPx: Int): Int = heightPx * 2

    /** The ceiling width offered to the autofill provider: as wide as the
     *  screen, but never narrower than [minWidthPx] even on a pathologically
     *  short/narrow host window. */
    fun maxWidthPx(heightPx: Int, screenWidthPx: Int): Int =
        screenWidthPx.coerceAtLeast(minWidthPx(heightPx))

    /** The chip background's corner radius: a quarter of the chip's height,
     *  same proportion the keyboard's own keycaps/pills use elsewhere in the
     *  skin, capped so it can never exceed a true "pill" (half the height). */
    fun cornerRadiusPx(heightPx: Int): Float = (heightPx / 4f).coerceIn(0f, heightPx / 2f)
}
