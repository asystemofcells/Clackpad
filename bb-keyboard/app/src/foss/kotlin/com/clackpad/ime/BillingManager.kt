package com.clackpad.ime

import android.app.Activity
import android.content.Context

/**
 * `foss` flavor stub for [BillingManager] — no Play Billing on this store.
 *
 * F-Droid forbids nonfree/Play-tied SDKs outright, so `billing-ktx` (and the
 * `com.android.vending.BILLING` permission it pulls in — dropped via the
 * `play`-only manifest overlay, see `app/src/play/AndroidManifest.xml`) are
 * excluded from this flavor's dependency graph entirely. This file exists so
 * `SettingsActivity` — which lives in `src/main` and is shared by both
 * flavors — needs zero changes to its billing call sites: same constructor,
 * same public members as `app/src/play/kotlin/.../BillingManager.kt`, all
 * of them no-ops.
 *
 * `pro_unlocked` itself is untouched here — it is a SharedPreferences flag
 * this class never reads. The keyboard already honors it as a plain boolean
 * wherever it's set (e.g. by a restored backup); this stub just never sets
 * it to true, since there is no purchase flow to verify one. See
 * `docs/ARCHITECTURE_NOTES.md` "Flavor design" for the full writeup.
 */
class BillingManager(
    @Suppress("UNUSED_PARAMETER") context: Context,
    @Suppress("UNUSED_PARAMETER") onProChanged: (Boolean) -> Unit
) {
    companion object {
        const val PRO_SKU = "clackpad_pro"
        const val PREFS = "clackpad_prefs"
        /** False in this stub — see the flag's doc comment on the `play`
         *  flavor's BillingManager for what it gates. */
        const val STORE_BILLING_SUPPORTED = false
    }

    /** Always null — this store build never fetches a price. */
    val priceText: String? = null

    /** No-op: nothing to connect to. */
    fun start() {}

    /** No-op: nothing to restore from. */
    fun queryOwned() {}

    /** Always fails — there is no billing flow to launch on this store. */
    fun launchPurchase(activity: Activity): Boolean = false

    /** No-op: nothing to disconnect from. */
    fun end() {}
}
