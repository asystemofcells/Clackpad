import SwiftUI
import UniformTypeIdentifiers
import ClackpadCore

/// Extensions: installed list (status, enable switch), safe mode, install from a file / link / the catalog,
/// detail (permissions, options, pages, remove), catalog browse with search and categories, install confirmation.
/// Kotlin source: ExtensionsActivity.kt (+ CatalogBrowse.kt).
struct ExtensionsHomeView: View {
    private let initialId: String?

    init() { self.init(id: nil) }
    /// Deep link `clackpad://extensions?id=…` opens that extension's detail.
    init(id: String?) { initialId = id }

    @StateObject private var vm = ExtensionsModel()
    @State private var pickFile = false
    @State private var linkPrompt = false
    @State private var link = ""
    @State private var detailId: String? = nil
    @State private var showDetail = false
    @State private var showCatalog = false
    @State private var snack: SnackMessage? = nil

    static let cpx = UTType(filenameExtension: "cpx") ?? .zip

    var body: some View {
        List {
            Section {
                Toggle(isOn: Binding(get: { vm.safeMode }, set: { vm.setSafeMode($0) })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Safe mode")
                        Text("Turns every extension off without uninstalling it.").font(.caption).foregroundColor(SectionsTheme.sub)
                    }
                }
            }
            Section("Install") {
                Button { showCatalog = true } label: { Label("Browse the catalog", systemImage: "square.grid.2x2") }
                Button { pickFile = true } label: { Label("Install from a file…", systemImage: "doc") }
                Button { linkPrompt = true } label: { Label("Install from a link…", systemImage: "link") }
            }
            Section("Installed") {
                if vm.rows.isEmpty {
                    Text("No extensions yet.").foregroundColor(SectionsTheme.sub)
                }
                ForEach(vm.rows) { r in
                    HStack {
                        Button { detailId = r.id; showDetail = true } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    Text(r.name).foregroundColor(SectionsTheme.fg)
                                    StatusChip(text: r.status, color: ExtensionsModel.statusColor(r.status))
                                }
                                Text("\(r.version) · \(r.author)").font(.caption).foregroundColor(SectionsTheme.sub)
                                if let why = r.disabledReason { Text(why).font(.caption).foregroundColor(SectionsTheme.bad) }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                        Toggle("Enabled", isOn: Binding(get: { r.enabled }, set: { vm.setEnabled(r.id, $0) }))
                            .labelsHidden()
                            .disabled(vm.safeMode)
                            .accessibilityLabel("\(r.name) enabled")
                    }
                }
            }
            Section {
                Text("Catalog: \(SectionsData.catalogURL)").font(.caption).foregroundColor(SectionsTheme.sub)
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .tint(SectionsTheme.accent)
        .navigationTitle("Extensions")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $showDetail) {
            if let id = detailId { ExtensionDetailView(id: id) { vm.reload() } }
        }
        .navigationDestination(isPresented: $showCatalog) { CatalogBrowseView(vm: vm) }
        .fileImporter(isPresented: $pickFile, allowedContentTypes: [Self.cpx, .zip, .data], allowsMultipleSelection: false) { r in
            if case .success(let urls) = r, let u = urls.first { vm.checkFile(u) }
        }
        .alert("Install from a link", isPresented: $linkPrompt) {
            TextField("https://…/extension.cpx", text: $link).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            Button("Download") { vm.checkLink(link); link = "" }
            Button("Cancel", role: .cancel) { link = "" }
        } message: { Text("Only install extensions from people you trust.") }
        .sheet(item: $vm.pending) { p in InstallConfirmSheet(pending: p) { vm.install(p) } }
        .snackBar($vm.snack)
        .onAppear {
            vm.reload()
            if let id = initialId, detailId == nil { detailId = id; showDetail = true }
        }
        .sectionScreen()
    }
}

@MainActor
final class ExtensionsModel: ObservableObject {
    @Published private(set) var rows: [ExtensionRow] = []
    @Published private(set) var safeMode = false
    @Published var pending: PendingInstall? = nil
    @Published var snack: SnackMessage? = nil
    @Published private(set) var catalog: [CatalogRow] = []
    @Published private(set) var catalogError: String? = nil
    @Published private(set) var catalogLoading = false
    @Published private(set) var busy = false

    func reload() {
        rows = SectionsData.extensions()
        safeMode = SectionsData.extensionsSafeMode
    }

    func setSafeMode(_ on: Bool) { SectionsData.setExtensionsSafeMode(on); reload() }
    func setEnabled(_ id: String, _ on: Bool) { SectionsData.setExtensionEnabled(id, on); reload() }

    func checkFile(_ url: URL) {
        guard let data = ScopedFile.read(url, limit: 8 * 1024 * 1024), data.count <= 8 * 1024 * 1024 else {
            snack = SnackMessage(text: "Could not read that file."); return
        }
        switch SectionsData.checkPackage(data) {
        case .success(let p): pending = p
        case .failure(.message(let m)): snack = SnackMessage(text: m)
        }
    }

    func checkLink(_ link: String) {
        busy = true
        Task {
            let r = await SectionsData.download(link: link)
            busy = false
            switch r {
            case .success(let p): pending = p
            case .failure(.message(let m)): snack = SnackMessage(text: m)
            }
        }
    }

    func checkCatalog(_ id: String) {
        busy = true
        Task {
            let r = await SectionsData.download(catalog: id)
            busy = false
            switch r {
            case .success(let p): pending = p
            case .failure(.message(let m)): snack = SnackMessage(text: m)
            }
        }
    }

    func install(_ p: PendingInstall) {
        pending = nil
        switch SectionsData.install(p) {
        case .success: snack = SnackMessage(text: p.replacing == nil ? "Installed \(p.name)." : "Updated \(p.name).")
        case .failure(.message(let m)): snack = SnackMessage(text: m)
        }
        reload()
        refreshInstalledFlags()
    }

    func loadCatalog() {
        guard !catalogLoading else { return }
        catalogLoading = true
        catalogError = nil
        Task {
            let r = await SectionsData.fetchCatalog()
            catalogLoading = false
            switch r {
            case .success(let c): catalog = c
            case .failure(.message(let m)): catalogError = m
            }
        }
    }

    private func refreshInstalledFlags() {
        let installed = Dictionary(rows.map { ($0.id, $0.version) }, uniquingKeysWith: { a, _ in a })
        catalog = catalog.map { c in
            CatalogRow(id: c.id, name: c.name, version: c.version, author: c.author, description: c.description, permissions: c.permissions,
                       status: c.status, category: c.category, tags: c.tags, sizeBytes: c.sizeBytes, sha256: c.sha256, homepage: c.homepage,
                       installedVersion: installed[c.id], hasUpdate: installed[c.id].map { $0 != c.version } ?? false)
        }
    }

    static func statusColor(_ s: String) -> Color {
        switch s {
        case "official": return SectionsTheme.green
        case "community": return SectionsTheme.blue
        case "fan-made": return SectionsTheme.pink
        default: return SectionsTheme.warn
        }
    }

    /// CatalogBrowse.humanSize.
    static func humanSize(_ b: Int) -> String {
        if b < 1024 { return "\(b) B" }
        if b < 1024 * 1024 { return String(format: "%.0f KB", Double(b) / 1024) }
        return String(format: "%.1f MB", Double(b) / 1024 / 1024)
    }
}

/// One extension: what it adds, permissions, options, pages, remove. Kotlin: ExtensionsActivity (DETAIL).
struct ExtensionDetailView: View {
    let id: String
    let onChange: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var row: ExtensionRow? = nil
    @State private var confirmRemove = false
    @State private var page: ExtensionRow.Page? = nil
    @State private var showPage = false
    @State private var snack: SnackMessage? = nil

    var body: some View {
        List {
            if let r = row {
                Section {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack { Text(r.name).font(.title3.bold()); StatusChip(text: r.status, color: ExtensionsModel.statusColor(r.status)) }
                        Text("\(r.version) · \(r.author) · \(r.source)").font(.caption).foregroundColor(SectionsTheme.sub)
                        if !r.description.isEmpty { Text(r.description).font(.subheadline) }
                        if !r.contributes.isEmpty { Text("Adds " + r.contributes.joined(separator: ", ")).font(.caption).foregroundColor(SectionsTheme.sub) }
                    }
                    Toggle("Enabled", isOn: Binding(get: { r.enabled }, set: { SectionsData.setExtensionEnabled(r.id, $0); load() }))
                    if let h = r.homepage, let u = URL(string: h), u.scheme == "https" {
                        Button("Homepage") { openURL(u) }
                    }
                }
                Section("Permissions") {
                    if r.permissions.isEmpty { Text("None").foregroundColor(SectionsTheme.sub) }
                    ForEach(r.permissions, id: \.self) { p in Text(SectionsData.permissionText(p)) }
                }
                if !r.options.isEmpty {
                    Section("Options") { ForEach(r.options) { o in OptionRow(extId: r.id, option: o) { ok in if !ok { snack = SnackMessage(text: "That value doesn't fit.") }; load() } } }
                }
                if !r.pages.isEmpty {
                    Section("Pages") {
                        ForEach(r.pages) { p in
                            Button(p.label) { page = p; showPage = true }.disabled(!r.enabled)
                        }
                    }
                }
                Section {
                    Button("Remove", role: .destructive) { confirmRemove = true }
                }
            } else {
                Text("This extension is not installed.").foregroundColor(SectionsTheme.sub)
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .tint(SectionsTheme.accent)
        .navigationTitle(row?.name ?? "Extension")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $showPage) {
            if let p = page { ExtensionPageView(extId: id, page: p.page) }
        }
        .confirmationDialog("Remove this extension?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Remove", role: .destructive) { SectionsData.uninstallExtension(id); onChange(); dismiss() }
        } message: { Text("Its files and options are deleted.") }
        .snackBar($snack)
        .onAppear { load() }
        .onDisappear { onChange() }
        .sectionScreen()
    }

    private func load() { row = SectionsData.extensionRow(id) }
}

/// One declared option, edited by type (toggle, choice, number, text). Kotlin: ExtensionsActivity.optionRow.
private struct OptionRow: View {
    let extId: String
    let option: ExtensionRow.Option
    let done: (Bool) -> Void
    @State private var text = ""

    var body: some View {
        switch option.type {
        case "toggle", "bool", "boolean":
            Toggle(option.label, isOn: Binding(get: { option.value == "true" }, set: { done(SectionsData.setExtensionOption(extId, key: option.key, value: $0 ? "true" : "false")) }))
        case "choice", "select":
            Picker(option.label, selection: Binding(get: { option.value }, set: { done(SectionsData.setExtensionOption(extId, key: option.key, value: $0)) })) {
                ForEach(option.choices, id: \.value) { c in Text(c.label).tag(c.value) }
            }
        default:
            VStack(alignment: .leading, spacing: 4) {
                Text(option.label).font(.caption).foregroundColor(SectionsTheme.sub)
                TextField(option.label, text: $text)
                    .keyboardType(option.type == "number" ? .decimalPad : .default)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .onSubmit { commit() }
                    .onAppear { text = option.value }
                HStack { Spacer(); AccentTextButton(title: "Save") { commit() } }
            }
        }
    }

    private func commit() {
        let v = String(text.prefix(option.maxLength))
        done(SectionsData.setExtensionOption(extId, key: option.key, value: v.isEmpty ? nil : v))
    }
}

/// The catalog: search, category chips, rows with Install / Update / Installed. Kotlin: ExtensionsActivity (BROWSE, CATALOG_DETAIL) + CatalogBrowse.
struct CatalogBrowseView: View {
    @ObservedObject var vm: ExtensionsModel
    @State private var query = ""
    @State private var category: String? = nil
    @State private var detail: CatalogRow? = nil

    private var categories: [String] { Array(Set(vm.catalog.compactMap(\.category))).sorted() }

    private var visible: [CatalogRow] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        return vm.catalog.filter { e in
            (category == nil || e.category == category) &&
            (q.isEmpty || e.name.lowercased().contains(q) || e.description.lowercased().contains(q) ||
             e.author.lowercased().contains(q) || e.tags.contains { $0.lowercased().contains(q) })
        }
        .sorted { ($0.hasUpdate ? 0 : 1, $0.name.lowercased()) < ($1.hasUpdate ? 0 : 1, $1.name.lowercased()) }
    }

    var body: some View {
        List {
            if !categories.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        WordChip(text: "All", color: category == nil ? SectionsTheme.accent : nil) { category = nil }
                        ForEach(categories, id: \.self) { c in
                            WordChip(text: c, color: category == c ? SectionsTheme.accent : nil) { category = c }
                        }
                    }
                }
                .listRowBackground(Color.clear)
            }
            if vm.catalogLoading { ProgressView().frame(maxWidth: .infinity) }
            if let e = vm.catalogError {
                VStack(alignment: .leading, spacing: 8) {
                    Text(e).foregroundColor(SectionsTheme.bad)
                    AccentTextButton(title: "Try again") { vm.loadCatalog() }
                }
            }
            ForEach(visible) { e in
                Button { detail = e } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 6) {
                            Text(e.name).foregroundColor(SectionsTheme.fg)
                            StatusChip(text: e.status, color: ExtensionsModel.statusColor(e.status))
                            Spacer()
                            Text(e.hasUpdate ? "Update" : e.installedVersion != nil ? "Installed" : "Install")
                                .font(.caption.bold()).foregroundColor(e.installedVersion != nil && !e.hasUpdate ? SectionsTheme.sub : SectionsTheme.accent)
                        }
                        Text(e.description).font(.caption).foregroundColor(SectionsTheme.sub).lineLimit(2)
                    }
                }
                .buttonStyle(.plain)
            }
        }
        .searchable(text: $query, prompt: "Search extensions")
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .navigationTitle("Catalog")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { vm.loadCatalog() }
        .sheet(item: $detail) { e in
            NavigationStack {
                List {
                    Section {
                        Text(e.description)
                        Text("\(e.version) · \(e.author)" + (e.sizeBytes.map { " · " + ExtensionsModel.humanSize($0) } ?? ""))
                            .font(.caption).foregroundColor(SectionsTheme.sub)
                    }
                    Section("Permissions") {
                        if e.permissions.isEmpty { Text("None").foregroundColor(SectionsTheme.sub) }
                        ForEach(e.permissions, id: \.self) { Text(SectionsData.permissionText($0)) }
                    }
                    Section {
                        Button(e.hasUpdate ? "Update" : e.installedVersion != nil ? "Reinstall" : "Install") {
                            detail = nil
                            vm.checkCatalog(e.id)
                        }
                        .disabled(vm.busy)
                    }
                }
                .navigationTitle(e.name)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { detail = nil } } }
            }
            .preferredColorScheme(.dark)
        }
        .onAppear { if vm.catalog.isEmpty { vm.loadCatalog() } }
        .sectionScreen()
    }
}

/// Install confirmation: name, size, SHA-256, permissions, the sideload warning. Kotlin: ExtensionsActivity.confirmInstall.
struct InstallConfirmSheet: View {
    let pending: PendingInstall
    let onInstall: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("\(pending.name) \(pending.version)").font(.headline)
                    Text("by \(pending.author)").foregroundColor(SectionsTheme.sub)
                    if let old = pending.replacing { Text("Replaces version \(old)").font(.caption).foregroundColor(SectionsTheme.sub) }
                    Text(ExtensionsModel.humanSize(pending.sizeBytes)).font(.caption).foregroundColor(SectionsTheme.sub)
                    Text("SHA-256 \(pending.sha256)").font(.caption2.monospaced()).foregroundColor(SectionsTheme.sub).textSelection(.enabled)
                }
                if pending.sideloaded {
                    Section {
                        Label("This extension does not come from the catalog. Only install it if you trust who sent it.", systemImage: "exclamationmark.triangle")
                            .foregroundColor(SectionsTheme.warn)
                    }
                }
                Section("It asks to") {
                    if pending.permissions.isEmpty { Text("Nothing beyond its own settings.").foregroundColor(SectionsTheme.sub) }
                    ForEach(pending.permissions, id: \.self) { Text(SectionsData.permissionText($0)) }
                }
            }
            .navigationTitle("Install extension?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Install") { onInstall(); dismiss() } }
            }
        }
        .preferredColorScheme(.dark)
    }
}
