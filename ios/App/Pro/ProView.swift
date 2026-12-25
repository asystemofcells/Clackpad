import SwiftUI
import ClackpadCore

/// The Pro screen: perks (FEATURES.md §15), price, Unlock, Restore. Kotlin source:
/// SettingsActivity.buildPro + BillingManager. Locked rows elsewhere route here with
/// `highlight` set to the perk the user tapped.
struct ProView: View {
    let highlight: String?
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var pro: ProStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Image(systemName: model.isPro ? "star.circle.fill" : "star.circle").font(.largeTitle).foregroundStyle(Theme.amber)
                    Text(model.isPro ? "Clackpad Pro is unlocked" : "Clackpad Pro").font(.title2.bold())
                    Text(model.isPro ? "Thank you for supporting a small, quiet app." :
                            "One purchase, yours for good. No subscription, no account, no tracking.")
                        .font(.subheadline).foregroundStyle(Theme.sub)
                    if let highlight, !model.isPro {
                        Label("\(highlight) is part of Pro.", systemImage: "lock.fill")
                            .font(.footnote).foregroundStyle(Theme.amber)
                    }
                }
                .padding(.vertical, 6)
            }
            Section("What you get") {
                ForEach(ProPerks.perks, id: \.self) { p in
                    Label(p, systemImage: "checkmark").foregroundStyle(Theme.fg)
                }
            }
            if !model.isPro {
                Section {
                    Button {
                        Task { await pro.purchase() }
                    } label: {
                        HStack {
                            Spacer()
                            Text(unlockLabel).bold()
                            Spacer()
                        }
                    }
                    .disabled(pro.state == .purchasing || pro.state == .loading)
                    Button("Restore purchase") { Task { await pro.restore() } }
                    if case let .unavailable(why) = pro.state { Text(why).font(.caption).foregroundStyle(Theme.sub) }
                    if let m = pro.message { Text(m).font(.caption).foregroundStyle(Theme.accent) }
                } footer: {
                    Text("Payment is handled by Apple. Clackpad never sees your payment details.")
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.bg)
        .navigationTitle("Clackpad Pro")
        .toolbar {
            if highlight != nil { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
        .task { if pro.product == nil { await pro.loadProduct() } }
    }

    /// `purchase()` asks the App Store again when it has no product, so the button is also the retry.
    private var unlockLabel: String {
        if pro.state == .purchasing { return "Purchasing…" }
        if let price = pro.priceText { return "Unlock Pro · \(price)" }
        return pro.state == .loading ? "Asking the App Store…" : "Try the App Store again"
    }
}
