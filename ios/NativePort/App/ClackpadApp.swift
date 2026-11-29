import SwiftUI
import UIKit

@main
struct ClackpadApp: App {
    var body: some Scene {
        WindowGroup {
            SetupView()
        }
    }
}

private struct SetupView: View {
    @State private var practiceText = ""
    @FocusState private var practicing: Bool

    var body: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    Label("Clackpad", systemImage: "keyboard")
                        .font(.largeTitle.bold())

                    VStack(alignment: .leading, spacing: 12) {
                        Text("Enable the keyboard").font(.headline)
                        Text("In Settings, go to General › Keyboard › Keyboards › Add New Keyboard and choose Clackpad.")
                        Button("Open Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        }
                        .buttonStyle(.borderedProminent)
                    }

                    VStack(alignment: .leading, spacing: 12) {
                        Text("Try it here").font(.headline)
                        Text("Tap the practice field, then use the globe key to switch to Clackpad. Drag on the space bar to move the cursor.")
                        TextEditor(text: $practiceText)
                            .focused($practicing)
                            .frame(minHeight: 100)
                            .padding(6)
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(.secondary))
                            .accessibilityLabel("Practice text")
                        if practicing {
                            Button("Done") { practicing = false }
                        }
                    }

                    Text("Clackpad works on-device without Full Access.")
                        .foregroundStyle(.secondary)
                    VStack(alignment: .leading, spacing: 14) {
                        NavigationLink(destination: StudioScreen()) {
                            Label("Clackpad Studio", systemImage: "slider.horizontal.3")
                        }
                        NavigationLink(destination: DictionaryScreen()) {
                            Label("Dictionary & Thesaurus", systemImage: "book")
                        }
                        NavigationLink(destination: CultureScreen()) {
                            Label("Clackpad Culture", systemImage: "gamecontroller")
                        }
                        NavigationLink(destination: NoticesView()) {
                            Label("Licences and attribution", systemImage: "info.circle")
                        }
                    }
                }
                .frame(maxWidth: 480, alignment: .leading)
                .padding(24)
                .frame(maxWidth: .infinity)
            }
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
    }
}

private struct NoticesView: View {
    private let notice = Bundle.main.url(forResource: "NOTICE", withExtension: "md")
        .flatMap { try? String(contentsOf: $0, encoding: .utf8) }

    var body: some View {
        ScrollView {
            Text(verbatim: notice ?? "Attribution is unavailable.")
                .frame(maxWidth: 640, alignment: .leading)
                .padding(24)
        }
        .navigationTitle("Licences")
    }
}
