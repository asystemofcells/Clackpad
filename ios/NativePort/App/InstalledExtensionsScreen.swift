import SwiftUI
import UniformTypeIdentifiers

struct InstalledExtensionsScreen: View {
    @State private var packages = KeyboardExtension.load()
    @State private var importing = false
    @State private var pending: KeyboardExtension?
    @State private var error: String?

    var body: some View {
        List {
            Section {
                Button("Import .cpx", systemImage: "square.and.arrow.down") { importing = true }
                if !packages.contains(where: { $0.id == "com.example.hello" }) {
                    Button("Install Hello sample", systemImage: "plus.circle") { installExample() }
                }
            } footer: {
                Text("Compatible extension actions insert text when you choose them on the keyboard.")
            }
            ForEach($packages) { $item in
                Section(item.name) {
                    Text(item.description)
                    Toggle("Enable text actions", isOn: $item.enabled)
                    ForEach($item.fields) { $field in
                        TextField(field.label, text: $field.value)
                            .onChange(of: field.value) { value in
                                if value.count > field.maximumLength {
                                    field.value = String(value.prefix(field.maximumLength))
                                }
                            }
                    }
                    ForEach(item.actions) { action in
                        Label(action.label, systemImage: "text.insert")
                    }
                    Button("Remove " + item.name, role: .destructive) {
                        packages.removeAll { $0.id == item.id }
                    }
                }
            }
        }
        .navigationTitle("Installed Extensions")
        .fileImporter(isPresented: $importing, allowedContentTypes: [
            UTType(filenameExtension: "cpx") ?? .data, .zip
        ]) {
            switch $0 {
            case .success(let url):
                Task {
                    do {
                        pending = try await Task.detached { try ExtensionInstaller.package(at: url) }.value
                    } catch {
                        self.error = error.localizedDescription
                    }
                }
            case .failure(let error): self.error = error.localizedDescription
            }
        }
        .alert("Install extension?", isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } })) {
            Button("Install") {
                if let pending {
                    packages.removeAll { $0.id == pending.id }
                    packages.append(pending)
                }
                pending = nil
            }
            Button("Cancel", role: .cancel) { pending = nil }
        } message: {
            if let pending { Text(pending.name + " " + pending.version + " · " + pending.description) }
        }
        .alert("Extensions", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(error ?? "") }
        .onChange(of: encodedPackages) { _ in
            do { try KeyboardExtension.save(packages) }
            catch { self.error = error.localizedDescription }
        }
    }

    private var encodedPackages: Data? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return try? encoder.encode(packages)
    }

    private func installExample() {
        do {
            guard let url = Bundle.main.url(forResource: "extension", withExtension: "json",
                                            subdirectory: "extensions-sdk/templates/hello") else {
                throw CocoaError(.fileReadNoSuchFile)
            }
            pending = try ExtensionInstaller.parse(Data(contentsOf: url))
        } catch {
            self.error = error.localizedDescription
        }
    }
}
