import Foundation
import StoreKit
import ClackpadCore

/// Clackpad Pro, a one-time non-consumable purchase. Kotlin source: BillingManager.kt
/// (Play Billing) → StoreKit 2. A verified transaction for `com.asoc.clackpad.pro` writes
/// `pro_unlocked = true` (the pref the keyboard and ProStatus read). Like Android, a
/// restore that finds nothing never clears the flag; unlike Android, a transaction Apple
/// revokes (a refund) does clear it.
@MainActor
final class ProStore: ObservableObject {
    enum State: Equatable { case loading, ready, purchasing, unavailable(String) }

    @Published private(set) var product: Product?
    @Published private(set) var state: State = .loading
    @Published var message: String?

    private var prefs: Prefs = Prefs.shared
    private var updates: Task<Void, Never>?

    /// The App Store's own price in the buyer's currency; nil until it answers. Never a guess.
    var priceText: String? { product?.displayPrice }

    func start(prefs: Prefs) async {
        self.prefs = prefs
        if updates == nil {
            updates = Task { [weak self] in
                for await result in Transaction.updates { await self?.handle(result) }
            }
        }
        await refreshEntitlement()
        await loadProduct()
    }

    func loadProduct() async {
        do {
            product = try await Product.products(for: [ProPerks.productID]).first
            state = product == nil ? .unavailable("The App Store isn't offering Clackpad Pro right now.") : .ready
        } catch {
            state = .unavailable("Couldn't reach the App Store. Check your connection and try again.")
        }
    }

    func purchase() async {
        guard let product else { await loadProduct(); return }
        state = .purchasing
        defer { if state == .purchasing { state = .ready } }
        do {
            switch try await product.purchase() {
            case .success(let verification):
                await handle(verification)
            case .pending:
                message = "Your purchase is waiting for approval. Pro unlocks as soon as it goes through."
            case .userCancelled:
                break
            @unknown default:
                break
            }
        } catch {
            message = "The purchase didn't go through: \(error.localizedDescription)"
        }
    }

    /// "Restore purchase": sync with the App Store, then re-read entitlements.
    func restore() async {
        var reached = true
        do { try await AppStore.sync() } catch { reached = false }
        let found = await refreshEntitlement()
        if !found && !reached { message = "Couldn't reach the App Store. Try again in a moment."; return }
        message = found ? "Pro restored. Thank you!" : "No previous Clackpad Pro purchase was found for this Apple ID."
    }

    @discardableResult
    func refreshEntitlement() async -> Bool {
        var found = false
        for await result in Transaction.currentEntitlements {
            if case .verified(let t) = result, t.productID == ProPerks.productID, t.revocationDate == nil { found = true }
        }
        if found { setPro(true) }   // never cleared on "not found" (BillingManager.restore)
        return found
    }

    private func handle(_ result: VerificationResult<Transaction>) async {
        guard case .verified(let t) = result, t.productID == ProPerks.productID else {
            if case .unverified = result { message = "The App Store couldn't verify that purchase." }
            return
        }
        setPro(t.revocationDate == nil)
        await t.finish()
    }

    private func setPro(_ on: Bool) {
        guard prefs.bool(ProPerks.prefKey, false) != on else { return }
        prefs.set(ProPerks.prefKey, on)
    }
}
