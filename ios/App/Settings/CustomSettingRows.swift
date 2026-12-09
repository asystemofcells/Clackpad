import SwiftUI
import PhotosUI
import UniformTypeIdentifiers
import ClackpadCore
import ClackpadKit

/// The bespoke rows SettingsActivity built by hand (`.custom(id)` in SettingsSchema).
struct CustomSettingRow: View {
    let id: String
    let spec: SettingSpec
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router

    var body: some View {
        switch id {
        case "setupChecklist": SetupChecklistRow()
        case "quickTheme": QuickThemeRow()
        case "customGrid": NavigationLink { CustomGridEditor() } label: { editorLabel(gridSummary) }
        case "themePacks": ThemePacksRow()
        case "rowItems": NavigationLink { RowItemsEditor() } label: { editorLabel(rowSummary) }
        case "chinImage": ChinImageRow(title: spec.title)
        case "chinStickers": ChinStickersRow()
        case "cornerRadius": CornerRadiusRow()
        case "cursorDevice": CursorDeviceRow()
        case "ctrlCombos": NavigationLink { CtrlCombosEditor(shiftTier: false) } label: { editorLabel(nil) }
        case "ctrlShiftCombos": NavigationLink { CtrlCombosEditor(shiftTier: true) } label: { editorLabel(nil) }
        case "learnedWords": NavigationLink { LearnedWordsEditor() } label: { editorLabel(nil) }
        case "userWords":
            NavigationLink { WordListEditor(key: "user_words", title: spec.title,
                                            blurb: "Words Clackpad should always know and suggest.") } label: { editorLabel(countLabel("user_words")) }
        case "neverCorrect":
            NavigationLink { WordListEditor(key: "no_correct", title: spec.title,
                                            blurb: "Words autocorrect will never change.") } label: { editorLabel(countLabel("no_correct")) }
        case "userCorrections": NavigationLink { CorrectionsEditor() } label: { editorLabel(nil) }
        case "navTabs": NavTabsRow()
        case "snippets": NavigationLink { SnippetsEditor() } label: { editorLabel(snippetSummary) }
        case "hapStyle": HapStyleRow(key: spec.key ?? spec.id, title: spec.title)
        case "keySound": KeySoundRow()
        case "gifLibrary": NavigationLink { MediaLibraryView(kind: .gifs) } label: { editorLabel(nil) }
        case "stickerLibrary": NavigationLink { MediaLibraryView(kind: .stickers) } label: { editorLabel(nil) }
        case "secretField": SecretFieldRow(key: spec.key ?? spec.id, title: spec.title)
        case "aiStatus": AIStatusRow()
        case "aiFeatures": AIFeaturesRow()
        case "modelCatalogue": NavigationLink { ModelCatalogueView() } label: { editorLabel(nil) }
        case "byoCard": ByoCard()
        case "backup": BackupRow()
        case "versionHistory": NavigationLink(value: AppRoute.versionHistory) { editorLabel(nil) }
        case "games":
            NavigationLink(value: AppRoute.typingGame) { Label("Typing speed game", systemImage: "keyboard") }
            NavigationLink(value: AppRoute.cultureGame) { Label("Culture quiz", systemImage: "globe.europe.africa") }
        case "aboutHero": AboutHero()
        default: Text(spec.title)   // "none": an Android-only row shown greyed with its reason
        }
    }

    private func editorLabel(_ detail: String?) -> some View {
        HStack {
            Text(spec.title)
            Spacer()
            if let detail { Text(detail).font(.caption).foregroundStyle(Theme.sub).lineLimit(1) }
        }
    }

    private func countLabel(_ key: String) -> String {
        let n = WordListCodec.decode(model.prefs.string(key, "")).count
        return n == 0 ? "None" : "\(n)"
    }
    private var gridSummary: String {
        let rows = CustomGridCodec.decode(model.prefs.string("custom_grid", "")) ?? []
        return rows.isEmpty ? "Not set" : CustomGridCodec.validate(rows).1
    }
    private var rowSummary: String {
        "\(RowItemsCodec.current(rowItems: model.prefs.string("row_items", ""), stripOrder: model.prefs.optionalString("strip_order")).count) tiles"
    }
    private var snippetSummary: String {
        let n = SnippetsCodec.decode(model.prefs.string("snippets", "")).count
        return n == 0 ? "None" : "\(n)"
    }
}

// MARK: - Setup & looks

struct SetupChecklistRow: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            check("Clackpad added under Keyboards", model.keyboardState != .notAdded)
            check("Full Access (optional)", model.keyboardState == .ready)
            HStack {
                Button("Guided setup") { router.showOnboarding = true }.buttonStyle(.borderedProminent)
                Button("Open Settings") { SystemSettings.open() }.buttonStyle(.bordered)
            }
        }
    }
    private func check(_ t: String, _ on: Bool) -> some View {
        Label(t, systemImage: on ? "checkmark.circle.fill" : "circle")
            .foregroundStyle(on ? Color(hex: "#3DDC84") : Theme.sub)
    }
}

/// SettingsActivity.quickThemePresets: one tap sets colourway, keycaps, fret, effect, cursor.
struct QuickThemeRow: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        let _ = model.revision
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(QuickTheme.all, id: \.id) { t in
                    let on = t.matches(model.prefs)
                    Button { t.apply(to: model.prefs) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            RoundedRectangle(cornerRadius: 8).fill(Color(hex: t.swatch)).frame(width: 96, height: 40)
                            Text(t.label).font(.footnote.bold()).foregroundStyle(on ? Theme.accent : Theme.fg)
                            Text(t.blurb).font(.caption2).foregroundStyle(Theme.sub).lineLimit(2).frame(width: 96, alignment: .leading)
                        }
                        .padding(8)
                        .background(RoundedRectangle(cornerRadius: 12).stroke(on ? Theme.accent : Color.white.opacity(0.1), lineWidth: on ? 2 : 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(t.label) theme")
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
        }
    }
}

/// Theme packs (ThemeStore: `<id>.cptheme` files, `theme_active`). Lists installed packs and
/// imports new ones into AppGroup/themes; the keyboard's theme engine validates and draws them.
struct ThemePacksRow: View {
    @EnvironmentObject var model: AppModel
    @State private var importing = false
    @State private var message: String?

    private var packs: [(id: String, name: String)] {
        let dir = AppGroup.directory(.themes)
        let files = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        return files.filter { $0.hasSuffix(".cptheme") }.sorted().compactMap { f in
            let id = String(f.dropLast(".cptheme".count))
            let d = try? Data(contentsOf: dir.appendingPathComponent(f))
            let o = d.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any]
            return (id, (o?["name"] as? String) ?? id)
        }
    }

    var body: some View {
        let _ = model.revision
        let active = model.prefs.string("theme_active", "default")
        VStack(alignment: .leading, spacing: 6) {
            Text("Theme")
            row(id: "default", name: "Default", active: active.isEmpty || active == "default", deletable: false)
            ForEach(packs, id: \.id) { p in row(id: p.id, name: p.name, active: active == p.id, deletable: true) }
            Button("Import a theme…") { importing = true }.font(.subheadline)
            if let message { Text(message).font(.caption).foregroundStyle(Theme.sub) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .data]) { result in
            guard case let .success(url) = result else { return }
            message = install(url)
        }
    }

    private func row(id: String, name: String, active: Bool, deletable: Bool) -> some View {
        HStack {
            Button { model.write("theme_active", id) } label: {
                Label(name, systemImage: active ? "checkmark.circle.fill" : "circle")
            }
            .buttonStyle(.plain)
            Spacer()
            if deletable {
                Button(role: .destructive) {
                    try? FileManager.default.removeItem(at: AppGroup.directory(.themes).appendingPathComponent(id + ".cptheme"))
                    if active { model.write("theme_active", "default") } else { DarwinNotify.post() }
                } label: { Image(systemName: "trash") }
                .buttonStyle(.borderless)
                .accessibilityLabel("Delete \(name)")
            }
        }
    }

    private func install(_ url: URL) -> String {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let d = try? Data(contentsOf: url), d.count < 2_000_000,
              let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              let id = o["id"] as? String, !id.isEmpty, id.count <= 48,
              id.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" || $0 == "." }),
              o["name"] is String else { return "That file isn't a Clackpad theme." }
        if packs.count >= 32 && !packs.contains(where: { $0.id == id }) { return "You can keep up to 32 themes." }
        do {
            try d.write(to: AppGroup.directory(.themes).appendingPathComponent(id + ".cptheme"), options: .atomic)
            model.write("theme_active", id)
            return "Installed."
        } catch { return "Couldn't save the theme." }
    }
}

/// "Use a custom image…" for the chin (Pro). Stored like Android: `chin_bg = url(data:image/jpeg;base64,…)`.
struct ChinImageRow: View {
    let title: String
    @EnvironmentObject var model: AppModel
    @State private var item: PhotosPickerItem?

    var body: some View {
        let isImage = model.prefs.string("chin_bg", "").hasPrefix("url(")
        VStack(alignment: .leading) {
            if model.isPro {
                PhotosPicker(title, selection: $item, matching: .images)
            } else {
                Button(title) { _ = model.proGate("Your own chin image") }
            }
            if isImage {
                Button("Clear chin image", role: .destructive) { model.write("chin_bg", "") }.font(.subheadline)
            }
        }
        .onChange(of: item) { newItem in
            guard let newItem else { return }
            Task {
                if let d = try? await newItem.loadTransferable(type: Data.self), let img = UIImage(data: d),
                   let jpeg = img.scaledToFit(maxSide: 1080).jpegData(compressionQuality: 0.8) {
                    model.write("chin_bg", "url(data:image/jpeg;base64,\(jpeg.base64EncodedString()))")
                }
                item = nil
            }
        }
    }
}

extension UIImage {
    func scaledToFit(maxSide: CGFloat) -> UIImage {
        let s = min(1, maxSide / max(size.width, size.height))
        if s >= 1 { return self }
        let target = CGSize(width: size.width * s, height: size.height * s)
        return UIGraphicsImageRenderer(size: target).image { _ in draw(in: CGRect(origin: .zero, size: target)) }
    }
}

struct ChinStickersRow: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        let raw = model.prefs.string("chin_stickers", "[]")
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("Chin Decoration")
                Spacer()
                Text("\(ChinStickerCodec.count(raw)) placed").font(.caption).foregroundStyle(Theme.sub)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(ChinStickerCodec.palette, id: \.self) { e in
                        Button(e) { model.write("chin_stickers", ChinStickerCodec.adding(e, to: raw)) }
                            .font(.title2).buttonStyle(.plain).accessibilityLabel("Add \(e)")
                    }
                }
            }
            Text("Drag stickers into place on the keyboard's chin; long-press one there to remove it.")
                .font(.caption).foregroundStyle(Theme.sub)
            if ChinStickerCodec.count(raw) > 0 {
                Button("Remove all stickers", role: .destructive) { model.write("chin_stickers", "[]") }.font(.subheadline)
            }
        }
    }
}

/// `pad_corner_radius`: 0..100, absent = Auto (SettingsActivity.cornerRadiusSlider).
struct CornerRadiusRow: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        let has = model.prefs.contains("pad_corner_radius")
        let v = model.prefs.int("pad_corner_radius", 20)
        VStack(alignment: .leading) {
            HStack {
                Text("Corner radius"); Spacer()
                Text(has ? "\(v)%" : "Auto").monospacedDigit().foregroundStyle(Theme.sub)
                Button("Auto") { model.write("pad_corner_radius", nil) }
                    .buttonStyle(.bordered).tint(has ? Theme.sub : Theme.accent).font(.caption)
            }
            Slider(value: Binding(get: { Double(v) }, set: { model.write("pad_corner_radius", Int($0.rounded())) }), in: 0...100, step: 1)
        }
    }
}

/// Trackball / pad colour plus the bezel ring (SettingsActivity.cursorCoverflow).
struct CursorDeviceRow: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        let isOrb = model.prefs.string("port_cursor", "pad") == "orb"
        let colours = isOrb ? ProPerks.trackballColours : ProPerks.padColours
        VStack(alignment: .leading, spacing: 10) {
            Text(isOrb ? "Trackball finish" : "Trackpad colour")
            SwatchRow(options: colours, selection: model.prefs.string("cursor_color", "")) { v in
                if v.hasPrefix("marble:"), !model.proGate("Marble & glowing trackball finishes") { return }
                model.write("cursor_color", v)
            }
            customPicker(key: "cursor_color")
            Text("Bezel ring")
            SwatchRow(options: ProPerks.rings, selection: model.prefs.string("cursor_ring", "")) { model.write("cursor_ring", $0) }
            customPicker(key: "cursor_ring")
        }
    }

    private func customPicker(key: String) -> some View {
        let cur = model.prefs.string(key, "")
        return ColorPicker(selection: Binding(get: { Color(hex: cur.hasPrefix("#") ? cur : "#8E7BFF") },
                                              set: { c in if model.proGate("Custom colours") { model.write(key, UIColor(c).hexString) } }),
                           supportsOpacity: false) {
            HStack(spacing: 4) {
                Text("Custom colour").font(.subheadline)
                if !model.isPro { Image(systemName: "lock.fill").font(.caption).foregroundStyle(Theme.amber) }
            }
        }
    }
}

// MARK: - Typing & feedback

/// Tools-panel fixed tabs (`nav_fixed_tabs`, up to 7).
struct NavTabsRow: View {
    @EnvironmentObject var model: AppModel
    var body: some View {
        let list = NavTabsCodec.current(model.prefs.string("nav_fixed_tabs", ""))
        VStack(alignment: .leading, spacing: 6) {
            HStack { Text("Fixed tabs"); Spacer(); Text("\(list.count)/\(NavTabsCodec.max)").font(.caption).foregroundStyle(Theme.sub) }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 100))], alignment: .leading, spacing: 6) {
                ForEach(NavTabsCodec.allTabs, id: \.id) { t in
                    let on = list.contains(t.id)
                    Button {
                        model.write("nav_fixed_tabs", NavTabsCodec.toggling(t.id, in: list).joined(separator: ","))
                    } label: {
                        Label(t.label, systemImage: on ? "checkmark.circle.fill" : "circle")
                            .font(.footnote).foregroundStyle(on ? Theme.accent : Theme.sub)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }
}

struct HapStyleRow: View {
    let key: String, title: String
    @EnvironmentObject var model: AppModel
    var body: some View {
        Picker(title, selection: model.string(key, "")) {
            Text("Follow").tag("")
            ForEach(SettingsSchema.hapticStyles, id: \.value) { Text($0.label).tag($0.value) }
            Text("Custom (Workbench)").tag("custom")
        }
        .pickerStyle(.menu)
    }
}

/// Key click sound, with "Custom" (Pro): a sound file from Files or one made in the Workbench.
struct KeySoundRow: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router
    @State private var importing = false
    @State private var message: String?

    var body: some View {
        let cur = model.prefs.string("key_sound", "off")
        let custom = model.prefs.string("key_sound_custom", "")
        VStack(alignment: .leading, spacing: 8) {
            Picker("Key Click Sound", selection: Binding(get: { cur }, set: { v in
                if v == "custom" {
                    guard model.proGate("Custom key-press sounds") else { return }
                    if custom.isEmpty { importing = true; return }
                }
                model.write("key_sound", v)
            })) {
                ForEach(SettingsSchema.keySounds, id: \.value) { Text($0.label).tag($0.value) }
            }
            .pickerStyle(.menu)
            if cur != "off" {
                Text("iOS plays keyboard sounds only with Full Access and when the ringer is on.").font(.caption).foregroundStyle(Theme.sub)
            }
            HStack {
                Button("Import a sound…") { if model.proGate("Custom key-press sounds") { importing = true } }
                Button("Design one") { if model.proGate("The Audio Effects & Haptics Workbench") { router.push(.workbench) } }
            }
            .font(.subheadline).buttonStyle(.bordered)
            if !custom.isEmpty { Text("Custom: \((custom as NSString).lastPathComponent)").font(.caption).foregroundStyle(Theme.sub) }
            if let message { Text(message).font(.caption).foregroundStyle(Theme.amber) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.audio, .wav, .mp3, .aiff]) { r in
            guard case let .success(url) = r else { return }
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            guard let d = try? Data(contentsOf: url), d.count <= 1_000_000 else { message = "Pick a short sound (under 1 MB)."; return }
            let name = "imported_" + url.lastPathComponent.replacingOccurrences(of: "/", with: "_")
            do {
                try d.write(to: AppGroup.directory(.sounds).appendingPathComponent(name), options: .atomic)
                model.write("key_sound_custom", name)
                model.write("key_sound", "custom")
                message = nil
            } catch { message = "Couldn't save that sound." }
        }
    }
}

/// A Keychain-held secret (SecretStore, shared with the keyboard through the App Group).
struct SecretFieldRow: View {
    let key: String, title: String
    @State private var value = ""
    @State private var saved = false
    var body: some View {
        VStack(alignment: .leading) {
            Text(title)
            HStack {
                SecureField("Paste key", text: $value)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                Button(saved ? "Saved" : "Save") {
                    SecretStore.set(key, value.trimmingCharacters(in: .whitespacesAndNewlines))
                    DarwinNotify.post(); saved = true
                }
                .buttonStyle(.bordered)
            }
            Text("Kept in the iOS Keychain on this device, never in backups.").font(.caption).foregroundStyle(Theme.sub)
        }
        .onAppear { value = SecretStore.get(key); saved = !value.isEmpty }
        .onChange(of: value) { _ in saved = false }
    }
}

// MARK: - GIF and sticker libraries

struct MediaLibraryView: View {
    enum Kind { case gifs, stickers }
    let kind: Kind
    @State private var names: [String] = []
    @State private var items: [PhotosPickerItem] = []
    @State private var importingFile = false
    @State private var message: String?

    var body: some View {
        List {
            Section {
                PhotosPicker(selection: $items, maxSelectionCount: 20, matching: .images) {
                    Label("Add from Photos", systemImage: "photo.on.rectangle")
                }
                Button { importingFile = true } label: { Label("Add from Files", systemImage: "folder") }
                if let message { Text(message).font(.caption).foregroundStyle(Theme.sub) }
            }
            Section(names.isEmpty ? "Nothing here yet" : "\(names.count) saved") {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 84))], spacing: 8) {
                    ForEach(names, id: \.self) { n in
                        thumb(n)
                            .contextMenu { Button("Delete", role: .destructive) { delete(n) } }
                    }
                }
            }
        }
        .navigationTitle(kind == .gifs ? "My GIFs" : "My Stickers")
        .onAppear(perform: reload)
        .onChange(of: items) { picked in
            guard !picked.isEmpty else { return }
            Task {
                for p in picked { if let d = try? await p.loadTransferable(type: Data.self) { add(d, name: nil) } }
                items = []; reload()
            }
        }
        .fileImporter(isPresented: $importingFile, allowedContentTypes: kind == .gifs ? [.gif, .image] : [.png, .image],
                      allowsMultipleSelection: true) { r in
            guard case let .success(urls) = r else { return }
            for u in urls {
                let s = u.startAccessingSecurityScopedResource()
                if let d = try? Data(contentsOf: u) { add(d, name: u.lastPathComponent) }
                if s { u.stopAccessingSecurityScopedResource() }
            }
            reload()
        }
    }

    private func thumb(_ n: String) -> some View {
        let url = kind == .gifs ? GifStore.shared.url(n) : StickerStore.shared.url(n)
        return Group {
            if let img = UIImage(contentsOfFile: url.path) {
                Image(uiImage: img).resizable().scaledToFill()
            } else {
                Image(systemName: "photo").foregroundStyle(Theme.sub)
            }
        }
        .frame(width: 84, height: 84).clipped().clipShape(RoundedRectangle(cornerRadius: 10))
        .accessibilityLabel(n)
    }

    private func add(_ d: Data, name: String?) {
        do {
            switch kind {
            case .gifs: _ = try GifStore.shared.add(data: d, suggestedName: name ?? "gif")
            case .stickers:
                let png = UIImage(data: d)?.scaledToFit(maxSide: 512).pngData() ?? d
                _ = try StickerStore.shared.add(pngData: png, suggestedName: name ?? "sticker")
            }
            message = nil
            DarwinNotify.post()
        } catch { message = "Couldn't add that file." }
    }

    private func delete(_ n: String) {
        switch kind {
        case .gifs: GifStore.shared.delete(n, resources: Resources.shared)
        case .stickers: StickerStore.shared.delete(n)
        }
        reload()
    }

    private func reload() {
        names = kind == .gifs ? GifStore.shared.list() : StickerStore.shared.list()
    }
}
