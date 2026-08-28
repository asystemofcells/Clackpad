package xyz.mdhv.clackpad

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Edge-to-edge inset plumbing for this app's Activities.
 *
 * WHY this exists at all: from `targetSdk` 36 (Android 16) edge-to-edge is
 * mandatory and `R.attr#windowOptOutEdgeToEdgeEnforcement` — the Android 15
 * escape hatch — is disabled on Android 16 devices. Every Activity window now
 * extends under the status bar, the navigation bar and any display cutout, so
 * a screen that does nothing draws its top row of content behind the clock.
 * The platform will not pad anything for us; each screen has to consume the
 * insets itself. See docs/REMAINING.md's targetSdk-36 entry.
 *
 * The IME service is deliberately NOT a client of this: `HorizKeebService`
 * owns a keyboard window whose geometry is computed from the display frame
 * (see that class's window-sizing kdoc, which spells out why it over-asks
 * rather than deriving from WindowInsets), and the landscape side strips are
 * `SYSTEM_ALERT_WINDOW` overlays. Neither is an Activity, so neither is
 * affected by Activity edge-to-edge enforcement.
 */

/**
 * Pad [this] view by whatever the system bars and display cutout occupy, on
 * top of whatever padding it already carries.
 *
 * The view's padding at call time is captured as the baseline and every
 * dispatch re-derives from it, so repeated inset dispatches (rotation, IME
 * show/hide, cutout changes on fold) can't accumulate padding — the naive
 * `setPadding(paddingLeft + insets.left, …)` grows without bound.
 *
 * @param includeIme also pad by the soft-keyboard inset. Only wanted on
 *   screens that actually raise the system IME: with the decor no longer
 *   fitting system windows, `adjustResize` stops resizing the window and the
 *   keyboard inset is delivered here instead. Screens that suppress the IME
 *   (Clackpad Config docks its own preview keyboard) must leave this false or
 *   they inherit a phantom bottom pad.
 * @param returnConsumed pass the insets on untouched by default so sibling
 *   views still see them; nothing in this app currently needs to consume.
 */
internal fun View.padForSystemBars(
    includeIme: Boolean = false,
    returnConsumed: Boolean = false
) {
    val baseLeft = paddingLeft
    val baseTop = paddingTop
    val baseRight = paddingRight
    val baseBottom = paddingBottom

    ViewCompat.setOnApplyWindowInsetsListener(this) { v, windowInsets ->
        var mask = WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout()
        if (includeIme) mask = mask or WindowInsetsCompat.Type.ime()
        val i = windowInsets.getInsets(mask)
        v.setPadding(
            baseLeft + i.left,
            baseTop + i.top,
            baseRight + i.right,
            baseBottom + i.bottom
        )
        if (returnConsumed) WindowInsetsCompat.CONSUMED else windowInsets
    }
    // The listener is attached after the first inset dispatch may already have
    // happened (setContentView runs before this), so ask for a redelivery.
    ViewCompat.requestApplyInsets(this)
}
