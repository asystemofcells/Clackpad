import SwiftUI
import ClackpadCore
import ClackpadKit

/// Settings › AI. Kotlin source: SettingsActivity.buildAi (status line, feature cards,
/// BYO card, Nooz catalogue). Routes on iOS: Apple's on-device model (Foundation Models,
/// iOS 26 with Apple Intelligence) or the user's own endpoint and key (BYO). The Android
/// Gemini Nano / downloadable-model routes have no iOS runtime.
struct AIStatusRow: View {
    var body: some View {
        let s = AIService.shared.onDeviceModelStatus
        VStack(alignment: .leading, spacing: 4) {
            Label(title(s), systemImage: s == "available" ? "sparkles" : "cpu")
                .foregroundStyle(s == "available" ? Theme.accent : Theme.fg)
            Text(detail(s)).font(.caption).foregroundStyle(Theme.sub)
        }
    }

    private func title(_ s: String) -> String {
        s == "available" ? "Apple's on-device model is available" : "Apple's on-device model isn't available"
    }
    private func detail(_ s: String) -> String {
        switch s {
        case "available": return "Rewrite, tone and smart complete run on this iPhone. Nothing leaves the device."
        case "notEnabled": return "Turn on Apple Intelligence in iOS Settings to use on-device AI tools."
        case "notEligible": return "This device can't run Apple Intelligence. Predictions use the on-device dictionary; you can add your own AI endpoint below."
        case "notReady": return "The model is still downloading. Check back later."
        default: return "Needs iOS 26 with Apple Intelligence. Predictions use the on-device dictionary; you can add your own AI endpoint below."
        }
    }
}

/// The four feature cards, each saying which route it would actually use (no claim of
/// on-device privacy for a request that goes to a BYO endpoint).
struct AIFeaturesRow: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        let _ = model.revision
        let byo = SecretStore.byoConfig(model.prefs) != nil
        let onDevice = AIService.shared.onDeviceAvailable
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("AI tools").font(.headline)
                Spacer()
                if !model.isPro {
                    Button { _ = model.proGate("AI rewrite tools") } label: {
                        Label("Pro", systemImage: "lock.fill").font(.caption.bold())
                    }.tint(Theme.amber).buttonStyle(.bordered)
                }
            }
            card("Rewrite & tone", "wand.and.stars", byo ? "Your endpoint (\(host))" : onDevice ? "On-device · Apple" : "Not available on this device")
            card("Translate", "character.bubble", byo ? "Your endpoint, then Apple Translation" : "Apple Translation · on-device")
            card("Next-word predictions", "text.word.spacing", model.prefs.bool("ai_predict", true) ? (onDevice || byo ? "AI + dictionary" : "Dictionary · on-device") : "Off")
            card("Smart sentence complete", "text.append", model.prefs.bool("ai_complete", false) ? (byo ? "Your endpoint" : onDevice ? "On-device · Apple" : "Not available") : "Off")
        }
    }

    private var host: String {
        URLComponents(string: SecretStore.get("byo_endpoint", prefs: model.prefs))?.host ?? "custom"
    }

    private func card(_ title: String, _ symbol: String, _ state: String) -> some View {
        HStack {
            Image(systemName: symbol).frame(width: 24).foregroundStyle(Theme.accent)
            VStack(alignment: .leading) {
                Text(title).font(.subheadline)
                Text(state).font(.caption).foregroundStyle(Theme.sub)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Bring Your Own AI: provider, endpoint, key (Keychain via SecretStore), model, Test.
struct ByoCard: View {
    @EnvironmentObject var model: AppModel
    @State private var endpoint = ""
    @State private var key = ""
    @State private var testing = false
    @State private var result: String?
    @State private var ok = false

    private static let presets: [(provider: String, label: String, endpoint: String, model: String)] = [
        ("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", RemoteAIRequest.defaultOpenAIModel),
        ("anthropic", "Anthropic", "https://api.anthropic.com", RemoteAIRequest.defaultAnthropicModel),
        ("gemini", "Google Gemini", "https://generativelanguage.googleapis.com", RemoteAIRequest.defaultGeminiModel),
    ]

    var body: some View {
        let enabled = model.prefs.bool("byo_enabled", false)
        VStack(alignment: .leading, spacing: 10) {
            Picker("Format", selection: model.string("byo_provider", "auto")) {
                Text("Detect from the address").tag("auto")
                Text("OpenAI-compatible").tag("openai")
                Text("Anthropic").tag("anthropic")
                Text("Google Gemini").tag("gemini")
            }
            .pickerStyle(.menu)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(Self.presets, id: \.provider) { p in
                        Button(p.label) {
                            endpoint = p.endpoint
                            SecretStore.set("byo_endpoint", p.endpoint, prefs: model.prefs)
                            model.write("byo_provider", p.provider)
                            if model.prefs.string("byo_model", "").isEmpty { model.write("byo_model", p.model) }
                        }
                        .buttonStyle(.bordered).font(.caption)
                    }
                }
            }
            TextField("Endpoint (https://…)", text: $endpoint)
                .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                .onSubmit { SecretStore.set("byo_endpoint", endpoint, prefs: model.prefs); DarwinNotify.post() }
            SecureField("API key", text: $key)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onSubmit { SecretStore.set("byo_key", key, prefs: model.prefs); DarwinNotify.post() }
            TextField("Model (e.g. \(RemoteAIRequest.defaultOpenAIModel))", text: model.string("byo_model", ""))
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            HStack {
                Button("Save") { save() }.buttonStyle(.borderedProminent)
                Button(testing ? "Testing…" : "Test") {
                    save(); testing = true; result = nil
                    AIService.shared.testRemote { r in
                        testing = false
                        switch r {
                        case .success: ok = true; result = "Connected."
                        case .failure(let e): ok = false; result = e.localizedDescription
                        }
                    }
                }
                .buttonStyle(.bordered)
                .disabled(testing || !enabled)
            }
            if let result { Text(result).font(.caption).foregroundStyle(ok ? Color(hex: "#3DDC84") : Theme.amber) }
            if !enabled { Text("Turn on “Use my own AI endpoint” to test it.").font(.caption).foregroundStyle(Theme.sub) }
            Text("Your key is stored in the iOS Keychain on this device and sent only to the address above, only when you use an AI action. It is never in backups.")
                .font(.caption).foregroundStyle(Theme.sub)
        }
        .onAppear {
            endpoint = SecretStore.get("byo_endpoint", prefs: model.prefs)
            key = SecretStore.get("byo_key", prefs: model.prefs)
        }
    }

    private func save() {
        SecretStore.set("byo_endpoint", endpoint.trimmingCharacters(in: .whitespacesAndNewlines), prefs: model.prefs)
        SecretStore.set("byo_key", key.trimmingCharacters(in: .whitespacesAndNewlines), prefs: model.prefs)
        DarwinNotify.post()
    }
}

/// The Nooz model catalogue (assets/models_catalogue.json), information only: iOS ships no
/// runtime for downloaded .task / GGUF models, so nothing here downloads.
struct ModelCatalogueView: View {
    var body: some View {
        let entries = Resources.shared.data("models_catalogue.json").map(ModelCatalogueEntry.parse) ?? []
        List {
            Section {
                Text(SettingsSchema.whyNoLocalModel).font(.footnote).foregroundStyle(Theme.sub)
            }
            Section("Catalogue") {
                ForEach(entries, id: \.id) { e in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack { Text(e.name).font(.subheadline.bold()); Spacer(); Text(e.sizeLabel).font(.caption).foregroundStyle(Theme.sub) }
                        Text([e.kind, e.params, e.quant, e.license].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.caption).foregroundStyle(Theme.sub)
                        if !e.note.isEmpty { Text(e.note).font(.caption) }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        .navigationTitle("Model catalogue")
    }
}
