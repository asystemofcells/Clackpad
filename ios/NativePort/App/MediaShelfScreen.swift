import ImageIO
import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct MediaShelfScreen: View {
    private struct Starter: Decodable {
        let file: String
        let title: String
        let keywords: [String]
    }

    private struct Item: Identifiable {
        let id: String
        let title: String
        let searchText: String
        let url: URL
        let type: UTType
        let bundled: Bool
    }

    @AppStorage("mediaShelfFavorites") private var favorites = ""
    @AppStorage("hiddenStarterMedia") private var hidden = ""
    @State private var items: [Item] = []
    @State private var query = ""
    @State private var importing = false
    @State private var error: String?
    @State private var confirmation: String?

    private static let maxSize = 12 * 1024 * 1024
    private static let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("MediaShelf", isDirectory: true)

    var body: some View {
        List {
            ForEach(visible) { item in
                HStack(spacing: 12) {
                    if let image = thumbnail(item.url) {
                        Image(uiImage: image).resizable().scaledToFit()
                            .frame(width: 54, height: 54)
                            .accessibilityHidden(true)
                    }
                    VStack(alignment: .leading, spacing: 5) {
                        Text(item.title)
                        Text(item.type == .gif ? "GIF" : "Sticker").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button {
                        toggleFavorite(item)
                    } label: {
                        Image(systemName: favoriteIDs.contains(item.id) ? "star.fill" : "star")
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(favoriteIDs.contains(item.id) ? "Remove favorite" : "Favorite")
                    Button {
                        copy(item)
                    } label: {
                        Image(systemName: "doc.on.doc")
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Copy " + item.title)
                }
                .swipeActions {
                    Button(role: .destructive) { remove(item) } label: { Label("Delete", systemImage: "trash") }
                }
            }
            if let confirmation { Text(confirmation).foregroundStyle(.secondary) }
            if visible.isEmpty { Text("No matching GIFs or stickers.").foregroundStyle(.secondary) }
        }
        .navigationTitle("GIFs and Stickers")
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always),
                    prompt: "Search GIFs and stickers")
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button { importing = true } label: { Image(systemName: "plus") }
                    .accessibilityLabel("Add GIF or sticker")
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.gif, .png, .jpeg]) { result in
            switch result {
            case .success(let file): add(file)
            case .failure(let error): self.error = error.localizedDescription
            }
        }
        .alert("GIFs and Stickers", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(error ?? "") }
        .task { refresh() }
    }

    private var favoriteIDs: Set<String> { Set(favorites.split(separator: "\n").map(String.init)) }

    private var visible: [Item] {
        let terms = query.lowercased().split(whereSeparator: \.isWhitespace)
        let published = items.filter { item in terms.allSatisfy { item.searchText.contains($0) } }
        return published.filter { favoriteIDs.contains($0.id) } + published.filter { !favoriteIDs.contains($0.id) }
    }

    private func toggleFavorite(_ item: Item) {
        var values = favoriteIDs
        if !values.insert(item.id).inserted { values.remove(item.id) }
        favorites = values.sorted().joined(separator: "\n")
    }

    private func refresh() {
        let local = (try? FileManager.default.contentsOfDirectory(at: Self.folder, includingPropertiesForKeys: nil)) ?? []
        var current = local.sorted { $0.lastPathComponent > $1.lastPathComponent }.compactMap { file -> Item? in
            guard let type = UTType(filenameExtension: file.pathExtension), [.gif, .png, .jpeg].contains(type) else { return nil }
            let title = file.deletingPathExtension().lastPathComponent.split(separator: "_", maxSplits: 1).last
                .map(String.init) ?? "Imported image"
            return Item(id: file.lastPathComponent, title: title, searchText: title.lowercased(), url: file, type: type, bundled: false)
        }
        let hiddenFiles = Set(hidden.split(separator: "\n").map(String.init))
        if let assets = Bundle.main.resourceURL?.appendingPathComponent("default_gifs"),
           let manifest = try? Data(contentsOf: assets.appendingPathComponent("manifest.json")),
           let starters = try? JSONDecoder().decode([Starter].self, from: manifest) {
            current += starters.filter { !hiddenFiles.contains($0.file) }.map {
                Item(id: $0.file, title: $0.title, searchText: ([$0.title] + $0.keywords).joined(separator: " ").lowercased(),
                     url: assets.appendingPathComponent($0.file), type: .gif, bundled: true)
            }
        }
        if let stickers = Bundle.main.resourceURL?.appendingPathComponent("default_stickers"),
           let paths = FileManager.default.enumerator(at: stickers, includingPropertiesForKeys: nil,
                                                       options: [.skipsHiddenFiles]) {
            let ordered = paths.compactMap { $0 as? URL }.filter { $0.pathExtension == "png" }
                .sorted { $0.path < $1.path }
            for file in ordered {
                let id = String(file.path.dropFirst(stickers.path.count + 1))
                guard !hiddenFiles.contains(id) else { continue }
                let stem = file.deletingPathExtension().lastPathComponent
                let unnumbered = stem.replacingOccurrences(of: #"^\d+-"#, with: "", options: .regularExpression)
                let title = unnumbered.replacingOccurrences(of: "-", with: " ").capitalized
                let pack = id.split(separator: "/").first.map(String.init) ?? ""
                current.append(Item(id: id, title: title, searchText: (title + " " + pack).lowercased(),
                                    url: file, type: .png, bundled: true))
            }
        }
        items = current
    }

    private func add(_ file: URL) {
        let scoped = file.startAccessingSecurityScopedResource()
        defer { if scoped { file.stopAccessingSecurityScopedResource() } }
        do {
            let reader = try FileHandle(forReadingFrom: file)
            defer { try? reader.close() }
            let data = try reader.read(upToCount: Self.maxSize + 1) ?? Data()
            guard data.count <= Self.maxSize,
                  let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let identifier = CGImageSourceGetType(source), let type = UTType(identifier as String),
                  [.gif, .png, .jpeg].contains(type), let extensionName = type.preferredFilenameExtension else {
                error = "Choose a GIF, PNG, or JPEG under 12 MB."
                return
            }
            let title = String(file.deletingPathExtension().lastPathComponent.prefix(80))
                .components(separatedBy: .newlines).joined(separator: " ")
            let name = String(Int(Date().timeIntervalSince1970 * 1_000)) + "-" + UUID().uuidString + "_" + title
            try FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
            try data.write(to: Self.folder.appendingPathComponent(name).appendingPathExtension(extensionName), options: .atomic)
            refresh()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func remove(_ item: Item) {
        do {
            if item.bundled {
                var files = Set(hidden.split(separator: "\n").map(String.init))
                files.insert(item.id)
                hidden = files.sorted().joined(separator: "\n")
            } else {
                try FileManager.default.removeItem(at: item.url)
            }
            if favoriteIDs.contains(item.id) { toggleFavorite(item) }
            refresh()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func thumbnail(_ url: URL) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let preview = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: 108
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: preview)
    }

    private func copy(_ item: Item) {
        do {
            let data = try Data(contentsOf: item.url)
            UIPasteboard.general.setItems([[item.type.identifier: data]], options: [.localOnly: true])
            confirmation = "Copied \(item.title). Paste it in an app that accepts images."
        } catch {
            self.error = error.localizedDescription
        }
    }
}
