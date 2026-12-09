import SwiftUI
import UniformTypeIdentifiers
import ClackpadCore

/// Backup & Restore. Kotlin source: SettingsActivity.exportConfig / importConfig (SAF
/// documents → fileExporter / fileImporter). The JSON itself is SettingsBackup's (data agent).
struct BackupRow: View {
    @EnvironmentObject var model: AppModel
    @State private var exportDoc: JSONFile?
    @State private var includeLearned = true
    @State private var importing = false
    @State private var pendingImport: Data?
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle("Include learned words", isOn: $includeLearned)
            HStack {
                Button("Export settings") { exportDoc = JSONFile(text: exportText()) }
                Button("Import settings") { importing = true }
            }
            .buttonStyle(.bordered)
            Text("Saved as a .clackpad.json file. API keys and your Pro purchase are never included.")
                .font(.caption).foregroundStyle(Theme.sub)
            if let message { Text(message).font(.caption).foregroundStyle(Theme.amber) }
        }
        .fileExporter(isPresented: Binding(get: { exportDoc != nil }, set: { if !$0 { exportDoc = nil } }),
                      document: exportDoc, contentType: .json, defaultFilename: fileName) { r in
            if case .success = r { message = "Exported." }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .data, .plainText]) { r in
            guard case let .success(url) = r else { return }
            let s = url.startAccessingSecurityScopedResource()
            defer { if s { url.stopAccessingSecurityScopedResource() } }
            guard let d = try? Data(contentsOf: url), d.count <= ConfigHistory.maxLength * 4 else { message = "Couldn't read that file."; return }
            pendingImport = d
        }
        .confirmationDialog("Replace your current settings with this backup?",
                            isPresented: Binding(get: { pendingImport != nil }, set: { if !$0 { pendingImport = nil } }),
                            titleVisibility: .visible) {
            Button("Import", role: .destructive) {
                if let d = pendingImport { message = BackupActions.restore(d, prefs: model.prefs) }
                pendingImport = nil
            }
        } message: { Text("Your current settings are kept in Version History, so you can go back.") }
    }

    private var fileName: String {
        let f = DateFormatter(); f.dateFormat = "yyyyMMdd"
        return "clackpad-settings-\(f.string(from: Date())).clackpad.json"
    }

    private func exportText() -> String {
        let data = Adapters.exportSettings(model.prefs)
        guard !includeLearned,
              var root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return String(data: data, encoding: .utf8) ?? "{}"
        }
        root.removeValue(forKey: "learned_words")
        if var p = root["prefs"] as? [String: Any] { p.removeValue(forKey: "learned_words"); root["prefs"] = p }
        let out = (try? JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys])) ?? data
        return String(data: out, encoding: .utf8) ?? "{}"
    }
}

enum BackupActions {
    /// Checkpoint the current config, then import. Returns a user-facing message.
    static func restore(_ data: Data, prefs: Prefs) -> String {
        ConfigHistory.snapshot(prefs: prefs, export: Adapters.exportSettings(prefs))
        do {
            try Adapters.importSettings(data, into: prefs)
            DarwinNotify.post()
            return "Settings restored."
        } catch {
            return "That file isn't a Clackpad settings backup."
        }
    }

    /// Once per app session: keep the two previous configs (SettingsActivity.maybeSnapshotHistory).
    nonisolated(unsafe) static var snapshotTaken = false
    static func snapshotOnce(prefs: Prefs) {
        guard !snapshotTaken else { return }
        snapshotTaken = true
        ConfigHistory.snapshot(prefs: prefs, export: Adapters.exportSettings(prefs))
    }
}

/// Version History: the two previous configs plus Restore Defaults.
/// Kotlin source: SettingsActivity.versionHistorySection / confirmRestoreHistory / confirmRestoreDefaults.
struct VersionHistoryView: View {
    @EnvironmentObject var model: AppModel
    @State private var restoring: ConfigHistory.Checkpoint?
    @State private var confirmDefaults = false
    @State private var message: String?

    var body: some View {
        let _ = model.revision
        let points = ConfigHistory.checkpoints(prefs: model.prefs)
        List {
            Section {
                Text("Clackpad keeps your two previous configurations, saved once per visit when something changed.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                if let message { Text(message).font(.caption).foregroundStyle(Theme.accent) }
            }
            Section("Checkpoints") {
                Label("Current settings", systemImage: "checkmark.circle.fill").foregroundStyle(Theme.accent)
                if points.isEmpty { Text("No earlier versions yet.").foregroundStyle(Theme.sub) }
                ForEach(points, id: \.slot) { p in
                    Button { restoring = p } label: {
                        HStack {
                            Label("Saved \(ConfigHistory.relativeTime(p.date))", systemImage: "clock.arrow.circlepath")
                            Spacer()
                            Text("Restore").font(.caption).foregroundStyle(Theme.accent)
                        }
                    }
                }
            }
            Section {
                Button("Restore defaults", role: .destructive) { confirmDefaults = true }
            } footer: {
                Text("Resets every setting. Your Pro purchase, API keys, notes and learned words stay.")
            }
        }
        .navigationTitle("Version History")
        .onAppear { BackupActions.snapshotOnce(prefs: model.prefs) }
        .confirmationDialog("Restore this version?", isPresented: Binding(get: { restoring != nil }, set: { if !$0 { restoring = nil } }),
                            titleVisibility: .visible) {
            Button("Restore", role: .destructive) {
                if let p = restoring { message = BackupActions.restore(Data(p.json.utf8), prefs: model.prefs) }
                restoring = nil
            }
        }
        .confirmationDialog("Restore every setting to its default?", isPresented: $confirmDefaults, titleVisibility: .visible) {
            Button("Restore defaults", role: .destructive) {
                ConfigHistory.snapshot(prefs: model.prefs, export: Adapters.exportSettings(model.prefs))
                ConfigHistory.restoreDefaults(prefs: model.prefs)
                DarwinNotify.post()
                message = "Defaults restored. Your previous settings are in the checkpoints above."
            }
        }
    }
}
