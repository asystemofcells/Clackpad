import SwiftUI
import UIKit
import ClackpadCore
#if canImport(MetricKit)
import MetricKit
#endif

/// Crash history. Kotlin source: CrashHistoryActivity.kt + CrashReport (local reports the
/// user can read, delete, or email themselves). On iOS the reports come from MetricKit
/// (`MXCrashDiagnostic`, delivered by the system to the app on a later launch, for the app
/// and, where iOS attributes them, its keyboard). They are stored as JSON files in
/// AppGroup/crashes and never sent anywhere unless the user taps "Email".
enum CrashHistory {
    static var directory: URL { AppGroup.directory(.crashes) }

    struct Entry: Identifiable, Hashable {
        let id: String
        let date: Date
        let summary: String
        let text: String
    }

    static func start() {
        #if canImport(MetricKit)
        MXMetricManager.shared.add(Subscriber.shared)
        #endif
    }

    static func list() -> [Entry] {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        return files.filter { $0.pathExtension == "json" || $0.pathExtension == "txt" }.compactMap { u in
            guard let text = try? String(contentsOf: u) else { return nil }
            let date = (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()
            return Entry(id: u.lastPathComponent, date: date, summary: summary(text), text: text)
        }
        .sorted { $0.date > $1.date }
    }

    static func remove(_ e: Entry) { try? FileManager.default.removeItem(at: directory.appendingPathComponent(e.id)) }
    static func removeAll() { list().forEach(remove) }

    static func save(_ json: Data, date: Date) {
        let name = "crash-\(Int64(date.timeIntervalSince1970 * 1000)).json"
        try? json.write(to: directory.appendingPathComponent(name), options: .atomic)
        // CrashHistoryActivity keeps the newest 20.
        for old in list().dropFirst(20) { remove(old) }
    }

    private static func summary(_ text: String) -> String {
        guard let d = text.data(using: .utf8),
              let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] else {
            return String(text.prefix(80))
        }
        let meta = (o["diagnosticMetaData"] as? [String: Any]) ?? o
        let ex = meta["exceptionType"].map { "exception \($0)" }
        let sig = meta["signal"].map { "signal \($0)" }
        let term = meta["terminationReason"] as? String
        let parts = [term, ex, sig].compactMap { $0 }
        return parts.isEmpty ? "Crash report" : parts.joined(separator: " · ")
    }

    #if canImport(MetricKit)
    final class Subscriber: NSObject, MXMetricManagerSubscriber {
        static let shared = Subscriber()
        func didReceive(_ payloads: [MXMetricPayload]) {}
        func didReceive(_ payloads: [MXDiagnosticPayload]) {
            for p in payloads {
                for c in p.crashDiagnostics ?? [] { CrashHistory.save(c.jsonRepresentation(), date: p.timeStampEnd) }
            }
        }
    }
    #endif
}

struct CrashHistoryView: View {
    @Environment(\.openURL) private var openURL
    @State private var entries: [CrashHistory.Entry] = []
    @State private var confirmClear = false

    var body: some View {
        List {
            Section {
                Text("Crash reports iOS hands to Clackpad stay on this iPhone. Nothing is sent unless you choose to email one.")
                    .font(.footnote).foregroundStyle(Theme.sub)
            }
            Section(entries.isEmpty ? "No crashes recorded" : "\(entries.count) reports") {
                ForEach(entries) { e in
                    NavigationLink {
                        ScrollView {
                            Text(e.text).font(.caption.monospaced()).textSelection(.enabled)
                                .frame(maxWidth: .infinity, alignment: .leading).padding()
                        }
                        .navigationTitle(ConfigHistory.relativeTime(e.date))
                        .toolbar { Button("Email") { email([e]) } }
                    } label: {
                        VStack(alignment: .leading) {
                            Text(e.summary).lineLimit(1)
                            Text(ConfigHistory.relativeTime(e.date)).font(.caption).foregroundStyle(Theme.sub)
                        }
                    }
                }
                .onDelete { idx in idx.map { entries[$0] }.forEach(CrashHistory.remove); reload() }
            }
            if !entries.isEmpty {
                Section {
                    Button("Email all reports") { email(entries) }
                    Button("Clear all", role: .destructive) { confirmClear = true }
                }
            }
        }
        .navigationTitle("Crash history")
        .onAppear(perform: reload)
        .confirmationDialog("Delete every crash report?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Delete all", role: .destructive) { CrashHistory.removeAll(); reload() }
        }
    }

    private func reload() { entries = CrashHistory.list() }

    private func email(_ list: [CrashHistory.Entry]) {
        // mailto bodies are length-limited; each report is trimmed and the user sees all of it.
        let body = "Clackpad \(AppInfo.version) (\(AppInfo.build)), iOS \(UIDevice.current.systemVersion)\n\n"
            + list.prefix(3).map { String($0.text.prefix(1500)) }.joined(separator: "\n\n---\n\n")
        var c = URLComponents(string: "mailto:\(Theme.House.supportEmail)")!
        c.queryItems = [URLQueryItem(name: "subject", value: "Clackpad crash report"), URLQueryItem(name: "body", value: body)]
        if let u = c.url { openURL(u) }
    }
}
