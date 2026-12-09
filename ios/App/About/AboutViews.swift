import SwiftUI
import UIKit
import ClackpadCore

/// About: hero, version, links. Kotlin source: AboutSection.kt + HouseBrand.kt.
struct AboutHero: View {
    @Environment(\.openURL) private var openURL
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 12).fill(Theme.House.clackpadAccent).frame(width: 48, height: 48)
                    .overlay(Image(systemName: "keyboard").foregroundStyle(.black))
                VStack(alignment: .leading) {
                    Text("Clackpad").font(.title2.bold())
                    Text(AppInfo.versionLine).font(.caption).foregroundStyle(Theme.sub)
                }
            }
            Text("A tactile keyboard that clacks. Made by \(Theme.House.name): \(Theme.House.tagline).")
                .font(.subheadline).foregroundStyle(Theme.sub)
            HStack {
                Button("Website") { openURL(Theme.House.clackpadURL) }
                Button("Contact") { openURL(URL(string: "mailto:\(Theme.House.supportEmail)?subject=Clackpad")!) }
                Button("Tip jar") { openURL(Theme.House.tipJarURL) }
            }
            .buttonStyle(.bordered).font(.footnote)
            Button("Terms") { openURL(Theme.House.termsURL) }.font(.footnote)
        }
        .padding(.vertical, 4)
    }
}

/// "The house": the other asystemofcells apps (assets/suite.json). Kotlin source: AboutSection.kt.
struct HouseView: View {
    @Environment(\.openURL) private var openURL
    var body: some View {
        let suite = Adapters.suite()
        List {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(Theme.House.name).font(.title3.bold()).foregroundStyle(Theme.House.ink)
                    Text(suite?.tagline ?? Theme.House.tagline).foregroundStyle(Theme.House.inkMuted)
                    Text(Theme.House.stemLine).font(.caption).foregroundStyle(Theme.House.inkFaint)
                }
            }
            ForEach(suite?.groups ?? [], id: \.id) { g in
                let apps = suite?.apps.filter { $0.group == g.id } ?? []
                if !apps.isEmpty {
                    Section {
                        ForEach(apps) { a in
                            Button { if let u = a.url { openURL(u) } } label: { appRow(a) }
                                .disabled(a.url == nil)
                        }
                    } header: { Text(g.title) } footer: { if let b = g.blurb { Text(b) } }
                }
            }
            Section {
                Button("Visit asystemofcells.com") { openURL(Theme.House.site) }
                Button("About the house") { openURL(Theme.House.aboutURL) }
            } footer: {
                if let f = suite?.fetched { Text("List as of \(f). Opening a link leaves the app.") }
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.House.surface)
        .navigationTitle("The house")
    }

    private func appRow(_ a: Adapters.SuiteApp) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Circle().fill(Color(hex: a.accent ?? "#888888")).frame(width: 12, height: 12).padding(.top, 5)
            VStack(alignment: .leading, spacing: 2) {
                HStack {
                    Text(a.name).foregroundStyle(Theme.House.ink).bold()
                    if a.isSelf { Text("you're here").font(.caption2).foregroundStyle(Theme.House.inkFaint) }
                    if let s = a.status, !s.isEmpty {
                        Text(s).font(.caption2.bold())
                            .foregroundStyle(s == "live" ? Theme.House.live : s == "beta" ? Theme.House.beta : Theme.House.inkMuted)
                    }
                }
                if let b = a.blurb { Text(b).font(.caption).foregroundStyle(Theme.House.inkMuted) }
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Licences & attribution (assets/licences/). Kotlin source: LicencesActivity + LicenceCatalog.
struct LicencesView: View {
    var body: some View {
        List(Adapters.licences()) { l in
            NavigationLink(l.title) {
                ScrollView {
                    Text(Resources.shared.text(l.path) ?? "")
                        .font(.footnote.monospaced()).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading).padding()
                }
                .navigationTitle(l.title)
            }
        }
        .navigationTitle("Licences & attribution")
    }
}

/// The privacy summary (docs/privacy.md, adapted to iOS) and a link to the full policy.
struct PrivacyView: View {
    @Environment(\.openURL) private var openURL
    var body: some View {
        List {
            Section("The short version") {
                point("Nothing you type leaves your iPhone. It goes only to the app you are typing in.")
                point("Clackpad collects nothing: no analytics, no accounts, no servers of its own.")
                point("Nothing is learned in password or other private fields.")
                point("Analytics & Trends is off unless you turn it on, and it is only ever shown to you.")
            }
            Section("Only if you turn them on") {
                point("Bring your own AI: the text you chose to rewrite, complete or translate goes to the endpoint you entered, with your key, when you tap an AI action.")
                point("Online GIF search: your search words and your own Tenor key go to Google's Tenor service.")
                point("Extensions: they fetch only from the catalogue you browse, and never see text from private fields.")
            }
            Section("Stays on this device") {
                point("Settings, themes, notes, snippets, learned words, clipboard history and crash reports, in the shared App Group storage of this app and its keyboard.")
                point("API keys are kept in the iOS Keychain and never included in backups.")
            }
            Section("iOS permissions") {
                point("Full Access (optional): haptics, shared settings, clipboard history and the optional network features above.")
                point("Microphone and speech recognition (optional): only when you use Dictate, recognised on the device.")
                point("Photos (optional): only the pictures you pick for stickers, GIFs or the chin.")
            }
            Section {
                Button("Read the full privacy policy") { openURL(Theme.House.privacyURL) }
            }
        }
        .navigationTitle("Privacy")
    }
    private func point(_ t: String) -> some View { Text(t).font(.subheadline) }
}

/// Farewell: shown when the app notices the keyboard was removed (FarewellPolicy).
/// Kotlin source: FarewellActivity.kt. Nothing is sent unless the user taps Send in Mail.
struct FarewellView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var chosen: Set<String> = []
    @State private var notes = ""
    @State private var optOut = false

    static let reasons = ["Too big, or too slow", "Kept disappearing or crashing", "Missing a feature I need",
                          "Typing accuracy", "I prefer another keyboard", "Just trying it out", "Something else"]

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("Sorry to see you go.").font(.title2.bold())
                    Text("If you have a moment, what didn't work? Pick any that apply.").foregroundStyle(Theme.sub)
                }
                Section {
                    ForEach(Self.reasons, id: \.self) { r in
                        Button {
                            if chosen.contains(r) { chosen.remove(r) } else { chosen.insert(r) }
                        } label: {
                            Label(r, systemImage: chosen.contains(r) ? "checkmark.circle.fill" : "circle")
                        }
                        .accessibilityAddTraits(chosen.contains(r) ? .isSelected : [])
                    }
                    TextField("Anything else? (optional)", text: $notes, axis: .vertical).lineLimit(2...5)
                }
                Section {
                    Button("Write the email") { send() }
                    Toggle("Don't ask again", isOn: $optOut)
                } footer: {
                    Text("Nothing is sent unless you tap Send — Clackpad has no analytics.")
                }
            }
            .navigationTitle("Feedback")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { close() } } }
        }
    }

    private func send() {
        let body = """
        Reason: \(chosen.isEmpty ? "(none given)" : Self.reasons.filter(chosen.contains).joined(separator: ", "))
        Notes: \(notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "(none)" : notes)

        — app/device context (edit or delete before sending) —
        Clackpad \(AppInfo.version) (\(AppInfo.build))
        iOS \(UIDevice.current.systemVersion) / \(UIDevice.current.model)
        """
        var c = URLComponents(string: "mailto:\(Theme.House.supportEmail)")!
        c.queryItems = [URLQueryItem(name: "subject", value: "Clackpad feedback"), URLQueryItem(name: "body", value: body)]
        if let u = c.url { openURL(u) }
        close()
    }

    private func close() {
        if optOut { model.write("farewell_opt_out", true) }
        dismiss()
    }
}
