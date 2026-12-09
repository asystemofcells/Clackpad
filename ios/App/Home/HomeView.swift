import SwiftUI
import ClackpadCore

/// Home: the three-section band (Customization · Dictionary & Thesaurus · Analytics &
/// Trends), the other big screens (Notes, Extensions, Games, Dictate) and the Settings
/// section list, with full-text settings search. Kotlin source: SettingsActivity.kt
/// (home list, section band, `searchSettings`).
struct HomeView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router

    var body: some View {
        let _ = model.revision
        List {
            if router.searchText.trimmingCharacters(in: .whitespaces).isEmpty {
                Section { KeyboardStatusCard() }
                Section { band }
                Section("Customization") {
                    ForEach(SettingsSection.allCases, id: \.self) { s in
                        NavigationLink(value: AppRoute.section(s, anchor: nil)) {
                            Label(s.title, systemImage: s.symbol)
                        }
                    }
                }
                Section("More") {
                    NavigationLink(value: AppRoute.notes) { Label("Notes", systemImage: "note.text") }
                    NavigationLink(value: AppRoute.extensions) { Label("Extensions", systemImage: "puzzlepiece.extension") }
                    NavigationLink(value: AppRoute.typingGame) { Label("Typing game", systemImage: "gamecontroller") }
                    NavigationLink(value: AppRoute.cultureGame) { Label("Culture quiz", systemImage: "globe.europe.africa") }
                    NavigationLink(value: AppRoute.dictate(saveAsNote: false)) { Label("Dictate", systemImage: "mic") }
                    if !model.isPro {
                        NavigationLink(value: AppRoute.pro) { Label("Clackpad Pro", systemImage: "star.circle") }
                    }
                }
            } else {
                SearchResultsSection(query: router.searchText)
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.bg)
        .navigationTitle("Clackpad")
        .searchable(text: $router.searchText, prompt: "Search settings")
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
    }

    private var band: some View {
        HStack(spacing: 10) {
            BandTile(title: "Customization", symbol: "slider.horizontal.3", tint: Theme.accent) {
                router.push(.section(.appearance, anchor: nil))
            }
            BandTile(title: "Dictionary & Thesaurus", symbol: "character.book.closed", tint: Theme.amber) {
                router.push(.dictionary)
            }
            BandTile(title: "Analytics & Trends", symbol: "chart.xyaxis.line", tint: Color(hex: "#3DDC84")) {
                router.push(.analytics)
            }
        }
        .listRowInsets(EdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8))
        .listRowBackground(Color.clear)
    }
}

private struct BandTile: View {
    let title: String, symbol: String, tint: Color
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 8) {
                Image(systemName: symbol).font(.title2).foregroundStyle(tint)
                Text(title).font(.footnote.weight(.semibold)).multilineTextAlignment(.center)
                    .foregroundStyle(Theme.fg).lineLimit(2).minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, minHeight: 96)
            .background(RoundedRectangle(cornerRadius: 16).fill(Theme.card))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(tint.opacity(0.35), lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(.isButton)
    }
}

/// Setup status at the top of Home (SettingsActivity's "Enable the keyboard" card).
struct KeyboardStatusCard: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            switch model.keyboardState {
            case .notAdded:
                Label("Clackpad isn't added yet", systemImage: "keyboard.badge.ellipsis").font(.headline)
                Text("Settings › General › Keyboard › Keyboards › Add New Keyboard › Clackpad.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                HStack {
                    Button("Show me how") { router.showOnboarding = true }.buttonStyle(.borderedProminent)
                    Button("Open Settings") { SystemSettings.open() }.buttonStyle(.bordered)
                }
            case .addedNoFullAccess:
                Label("Clackpad is ready to type", systemImage: "checkmark.circle").font(.headline)
                Text("Full Access is off. Typing, glide and autocorrect work; haptics, the shared clipboard and online features need it.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                NavigationLink(value: AppRoute.fullAccess) { Text("What Full Access allows").font(.footnote) }
            case .ready:
                Label("Clackpad is ready", systemImage: "checkmark.seal.fill").font(.headline).foregroundStyle(Color(hex: "#3DDC84"))
                Text("Everything is set up. Clackpad collects nothing.").font(.footnote).foregroundStyle(Theme.sub)
            }
        }
        .padding(.vertical, 4)
    }
}

/// Settings search results (SettingsSearch in ClackpadCore).
struct SearchResultsSection: View {
    let query: String
    @EnvironmentObject var router: Router

    var body: some View {
        let hits = SettingsSearch.search(query)
        Section(hits.isEmpty ? "No matches" : "Results") {
            ForEach(Array(hits.enumerated()), id: \.offset) { _, hit in
                Button {
                    router.go(hit.destination)
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(hit.title).foregroundStyle(hit.unavailableReason == nil ? Theme.fg : Theme.sub)
                        Text(subtitle(hit)).font(.caption).foregroundStyle(Theme.sub).lineLimit(2)
                    }
                }
            }
        }
    }

    private func subtitle(_ hit: SettingsSearchHit) -> String {
        if let r = hit.unavailableReason { return r }
        switch hit.destination {
        case let .section(s, anchor): return [s.title, anchor].compactMap { $0 }.joined(separator: " › ")
        case .dictionary: return "Dictionary & Thesaurus"
        case .notes: return "Notes"
        case .extensions: return "Extensions"
        case .analytics: return "Analytics & Trends"
        case .pro: return "Clackpad Pro"
        case .dictate: return "Dictate"
        case .games: return "Games"
        case .onboarding: return "Setup"
        }
    }
}

enum SystemSettings {
    /// iOS only lets an app open its OWN page in Settings (the keyboard list is one level up).
    static func open() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
}
