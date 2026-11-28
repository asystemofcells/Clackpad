package xyz.mdhv.clackpad

import android.graphics.Color

/**
 * The maker's house brand: asystemofcells (https://asystemofcells.com).
 *
 * One place for the name, the links and the few design tokens the About, The House and
 * Licences screens borrow from the site, so a future move is a one-file change. Everything
 * here is a constant: the app is offline and nothing is fetched. The Android package id
 * `xyz.mdhv.clackpad` is deliberately NOT part of the brand and is never derived from this
 * (see docs/BRANDING.md).
 *
 * Tokens are the site's own CSS custom properties (`:root` of its stylesheet):
 * `--bg #0b0b0c`, `--surface #121212`, `--ink #f0ede6`, `--ink-muted rgba(240,237,230,.62)`,
 * `--ink-faint .34`, `--hairline .12`, `--radius 10px`, product-page pills fully rounded,
 * status colours live `#3ddc84` / beta `#08fed5`. The site sets its type in Hyle Grotesk; no
 * licence to ship that font is on record, so the app uses the system sans at the same weights
 * and tracking instead of bundling a copy.
 */
object HouseBrand {
    /** Written lower-case, exactly as the site writes it. */
    const val NAME = "asystemofcells"
    /** The site's own `<title>` tagline. */
    const val TAGLINE = "small, quiet apps, on your device"
    /** The headline of the site's About page. */
    const val STEM_LINE = "Cells interlinked within one stem."

    const val SITE = "https://asystemofcells.com"
    const val CLACKPAD_URL = "$SITE/clackpad"
    const val ABOUT_URL = "$SITE/about"
    const val PRIVACY_URL = "$SITE/privacy"
    const val TERMS_URL = "$SITE/clackpad/terms"
    const val CONTACT_URL = "$SITE/contact"
    const val TIP_JAR_URL = "https://ko-fi.com/asystemofcells"

    /**
     * The one address the site's /contact page gives ("Bug reports, feature requests, or
     * anything else"). Shown on the About screen and handed out by the crash-recovery
     * screen, the health card's Share report and Crash History. Nothing is ever sent without
     * an explicit tap: every path is an Intent hand-off to the user's own mail app.
     */
    const val SUPPORT_EMAIL = "clackpad@asystemofcells.com"

    // House tokens (see the class comment).
    val BG: Int = Color.parseColor("#0B0B0C")
    val SURFACE: Int = Color.parseColor("#121212")
    val INK: Int = Color.parseColor("#F0EDE6")
    val INK_MUTED: Int = Color.argb(158, 240, 237, 230)   // .62
    val INK_FAINT: Int = Color.argb(87, 240, 237, 230)    // .34
    val HAIRLINE: Int = Color.argb(31, 240, 237, 230)     // .12
    const val RADIUS_DP = 10f
    const val PILL_RADIUS_DP = 999f

    /** Clackpad's own accent on the site (its card, its page tint). */
    val CLACKPAD_ACCENT: Int = Color.parseColor("#E8A33D")
    /** The house mark's ring colour (favicon.svg). */
    val MARK_AMBER: Int = Color.parseColor("#E0A458")
    val STATUS_LIVE: Int = Color.parseColor("#3DDC84")
    val STATUS_BETA: Int = Color.parseColor("#08FED5")
}
