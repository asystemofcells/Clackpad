import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct WritingToolsScreen: View {
    @State private var action = LocalWritingAction.proofread
    @State private var language = LocalWritingAction.TranslationLanguage.english
    @State private var input = ""
    @State private var result = ""
    @State private var error: String?
    @State private var request: Task<Void, Never>?
    @FocusState private var editing: Bool
    @Environment(\.scenePhase) private var phase
    @State private var unavailable = LocalWritingAction.unavailable

    var body: some View {
        List {
            if let unavailable {
                Text(unavailable)
                    .accessibilityIdentifier("On-device model status")
            } else {
                Section {
                    Picker("Action", selection: $action) {
                        ForEach(LocalWritingAction.allCases, id: \.self) { Text($0.rawValue) }
                    }
                    if action == .translate {
                        Picker("Translate to", selection: $language) {
                            ForEach(LocalWritingAction.TranslationLanguage.allCases, id: \.self) { Text($0.rawValue) }
                        }
                    }
                    TextEditor(text: $input)
                        .frame(minHeight: 100)
                        .focused($editing)
                        .accessibilityLabel("Source text")
                    if request == nil {
                        Button(action.rawValue, action: generate)
                            .accessibilityIdentifier("writing.generate")
                            .disabled(input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                      || input.count > LocalWritingAction.maxLength)
                    } else {
                        ProgressView()
                        Button("Cancel", action: cancel)
                    }
                } footer: {
                    Text("Text is processed on this device. Enter up to 2,000 characters.")
                }
                if let error {
                    Text(error).foregroundStyle(.secondary).accessibilityIdentifier("writing.error")
                }
                if !result.isEmpty {
                    Section("Result") {
                        Text(result).textSelection(.enabled).accessibilityIdentifier("writing.output")
                        Button("Copy result") {
                            UIPasteboard.general.setItems([[UTType.plainText.identifier: result]], options: [.localOnly: true])
                        }
                        Button("Use result as source") {
                            input = result
                            result = ""
                        }
                    }
                }
            }
        }
        .navigationTitle("Writing Tools")
        .onChange(of: phase) { if $0 == .active { unavailable = LocalWritingAction.unavailable } }
        .onDisappear(perform: cancel)
    }

    private func generate() {
        editing = false
        result = ""
        error = nil
        let text = input
        let selectedAction = action
        let target = language
        request = Task {
            do {
                let generated = try await selectedAction.run(text, language: target)
                guard !Task.isCancelled else { return }
                result = generated
            } catch {
                guard !Task.isCancelled else { return }
                self.error = LocalWritingAction.unavailable
                    ?? "The on-device model couldn’t finish this request. Try again when Apple Intelligence is ready."
            }
            request = nil
        }
    }

    private func cancel() {
        request?.cancel()
        request = nil
    }
}
