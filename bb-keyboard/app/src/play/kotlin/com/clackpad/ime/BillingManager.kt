package com.clackpad.ime

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.*

/**
 * Thin wrapper around Play Billing for the one-time "Clackpad Pro" unlock.
 *
 * store flavors (docs/ARCHITECTURE_NOTES.md "Flavor design"): THIS is the
 * `play` flavor's implementation — the real Play Billing client. The `foss`
 * flavor source set (`app/src/foss/kotlin/.../BillingManager.kt`) ships a
 * no-op stub with the exact same public surface (constructor, [start],
 * [priceText], [launchPurchase], [queryOwned], [end], and this
 * [STORE_BILLING_SUPPORTED] flag) so `SettingsActivity` needs zero call-site
 * changes — only a branch on [STORE_BILLING_SUPPORTED] in the Pro section's
 * UI. Never let the two files' public surfaces drift apart.
 *
 * Product: a single non-consumable in-app product with id [PRO_SKU] (create it in
 * the Play Console as a Managed product before release — see LAUNCH.md). On a
 * verified purchase (or a restore) we persist `pro_unlocked=true`; the keyboard
 * already reacts to that flag (drops the chin watermark, unlocks Pro extras).
 *
 * Everything degrades gracefully: if Billing is unavailable (no Play, offline,
 * product not yet live), [priceText] returns null and the UI shows a fallback.
 */
class BillingManager(
    private val context: Context,
    private val onProChanged: (Boolean) -> Unit
) {
    companion object {
        const val PRO_SKU = "clackpad_pro"
        const val PREFS = "clackpad_prefs"
        /** True in the `play` flavor (this file); false in the `foss` stub.
         *  Gates whether SettingsActivity's Pro section shows the real
         *  Unlock/Restore controls or the disabled "coming soon" state. */
        const val STORE_BILLING_SUPPORTED = true
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var productDetails: ProductDetails? = null
    var priceText: String? = null
        private set

    private val purchaseListener = PurchasesUpdatedListener { result, purchases ->
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            purchases.forEach { handlePurchase(it) }
        }
    }

    private val client: BillingClient = BillingClient.newBuilder(context)
        .setListener(purchaseListener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    fun start() {
        if (client.isReady) { queryProduct(); queryOwned(); return }
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryProduct(); queryOwned()
                }
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    private fun queryProduct() {
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(PRO_SKU)
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build()))
            .build()
        // Billing v8+ hands the callback a QueryProductDetailsResult rather than
        // v7's bare List<ProductDetails> — the one breaking change on the v7→v9
        // path for this class. `unfetchedProductList` (the other half of the new
        // result) is deliberately ignored: a miss here just means no price, which
        // is already the graceful-degradation case [priceText] documents.
        client.queryProductDetailsAsync(params) { result, productDetailsResult ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                productDetails = productDetailsResult.productDetailsList.firstOrNull()
                priceText = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
            }
        }
    }

    /** Restore a previous purchase (also called on launch). */
    fun queryOwned() {
        client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP).build()
        ) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val owns = purchases.any {
                    it.products.contains(PRO_SKU) &&
                        it.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                purchases.forEach { handlePurchase(it) }
                if (!owns) { /* leave any local flag as-is; tests may set it manually */ }
            }
        }
    }

    fun launchPurchase(activity: Activity): Boolean {
        val pd = productDetails ?: return false
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(pd).build()))
            .build()
        val r = client.launchBillingFlow(activity, params)
        return r.responseCode == BillingClient.BillingResponseCode.OK
    }

    private fun handlePurchase(p: Purchase) {
        if (p.purchaseState != Purchase.PurchaseState.PURCHASED) return
        if (!p.products.contains(PRO_SKU)) return
        setPro(true)
        if (!p.isAcknowledged) {
            client.acknowledgePurchase(
                AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(p.purchaseToken).build()) {}
        }
    }

    private fun setPro(on: Boolean) {
        if (prefs.getBoolean("pro_unlocked", false) == on) { onProChanged(on); return }
        prefs.edit().putBoolean("pro_unlocked", on).apply()
        onProChanged(on)
    }

    fun end() { runCatching { client.endConnection() } }
}
