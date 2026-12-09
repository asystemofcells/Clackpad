import SwiftUI
import ClackpadCore

/// One Settings section, rendered from `SettingsSchema` (ClackpadCore). Kotlin source:
/// SettingsActivity.kt (`buildKeys`, `buildAppearance`, ... and the `carSelect`/`toggle`/
/// `slider` row helpers). Groups are the Android section headers; `anchor` scrolls to one
/// (search results and `clackpad://settings/<section>/<group>` links).
struct SettingsSectionView: View {
    let section: SettingsSection
    let anchor: String?
    @EnvironmentObject var model: AppModel

    var body: some View {
        let _ = model.revision
        ScrollViewReader { proxy in
            List {
                if section.showsPreview, model.prefs.bool("preview_enabled", true) {
                    Section { PreviewPanel() }
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                }
                ForEach(groups, id: \.title) { g in
                    Section {
                        ForEach(g.specs, id: \.id) { SettingRow(spec: $0) }
                    } header: {
                        if !g.title.isEmpty { Text(g.title) }
                    }
                    .id(g.title)
                }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.bg)
            .navigationTitle(section.title)
            .navigationBarTitleDisplayMode(.inline)
            .onAppear {
                guard let anchor else { return }
                let target = groups.first { $0.title.caseInsensitiveCompare(anchor) == .orderedSame }?.title
                    ?? groups.first { $0.specs.contains { $0.id == anchor || $0.key == anchor } }?.title
                if let target {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) {
                        withAnimation { proxy.scrollTo(target, anchor: .top) }
                    }
                }
            }
        }
    }

    private struct SpecGroup { let title: String; var specs: [SettingSpec] }

    private var groups: [SpecGroup] {
        var out: [SpecGroup] = []
        for spec in SettingsSchema.specs(in: section) where spec.availability.isShown && spec.visibleWhen.holds(model.prefs) {
            let t = spec.group ?? ""
            if let i = out.firstIndex(where: { $0.title == t }) { out[i].specs.append(spec) }
            else { out.append(SpecGroup(title: t, specs: [spec])) }
        }
        return out
    }
}

/// One row: the control for `spec.kind`, greyed with its reason when iOS cannot honour it,
/// a lock when it is a Pro perk, and an (i) for the Android help text.
struct SettingRow: View {
    let spec: SettingSpec
    @EnvironmentObject var model: AppModel
    @State private var showInfo = false

    private var locked: Bool {
        if case .pro = spec.pro { return !model.isPro }
        return false
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            control
                .disabled(!spec.availability.isUsable)
                .opacity(spec.availability.isUsable ? 1 : 0.45)
            if let note = availabilityNote {
                Text(note).font(.caption).foregroundStyle(Theme.sub)
            }
        }
        .alert(spec.title, isPresented: $showInfo) {
            Button("OK", role: .cancel) {}
        } message: { Text(spec.info ?? "") }
    }

    private var availabilityNote: String? {
        switch spec.availability {
        case .available: return nil
        case .unavailable(let r): return r
        case .hidden: return nil
        case .needsFullAccess(let r): return model.keyboardState == .ready ? nil : r
        }
    }

    @ViewBuilder private var titleLabel: some View {
        HStack(spacing: 6) {
            Text(spec.title)
            if locked { Image(systemName: "lock.fill").font(.caption).foregroundStyle(Theme.amber) }
            if spec.info != nil {
                Button { showInfo = true } label: { Image(systemName: "info.circle").font(.caption) }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("About \(spec.title)")
            }
        }
    }

    @ViewBuilder private var control: some View {
        let p = model.prefs
        let key = spec.key ?? spec.id
        let def = SettingsSchema.effectiveDefault(spec, prefs: p)
        if locked, case .pro(let feature) = spec.pro, !isLinkOrCustom {
            Button { _ = model.proGate(feature) } label: {
                HStack { titleLabel; Spacer(); Text("Pro").font(.caption.bold()).foregroundStyle(Theme.amber) }
            }
            .foregroundStyle(Theme.fg)
        } else {
            switch spec.kind {
            case .toggle(let d):
                Toggle(isOn: model.bool(key, (def as? Bool) ?? d)) { titleLabel }
            case let .boolChoice(d, f, t):
                VStack(alignment: .leading) {
                    titleLabel
                    Picker(spec.title, selection: model.bool(key, (def as? Bool) ?? d)) {
                        Text(f).tag(false); Text(t).tag(true)
                    }
                    .pickerStyle(.segmented).labelsHidden()
                }
            case let .choice(d, options, customColour):
                ChoiceControl(spec: spec, key: key, def: (def as? String) ?? d, options: options,
                              customColour: customColour, title: AnyView(titleLabel))
            case let .intSlider(d, lo, hi, step, unit):
                let b = model.int(key, (def as? Int) ?? d)
                VStack(alignment: .leading) {
                    HStack { titleLabel; Spacer(); Text("\(b.wrappedValue)\(unit ?? "")").monospacedDigit().foregroundStyle(Theme.sub) }
                    Slider(value: Binding(get: { Double(b.wrappedValue) }, set: { b.wrappedValue = Int($0.rounded()) }),
                           in: Double(lo)...Double(hi), step: Double(step))
                }
            case let .floatSlider(d, lo, hi, step):
                let b = model.double(key, (def as? Double) ?? d)
                VStack(alignment: .leading) {
                    HStack { titleLabel; Spacer(); Text(String(format: step < 0.1 ? "%.2f" : "%.1f", b.wrappedValue)).monospacedDigit().foregroundStyle(Theme.sub) }
                    Slider(value: Binding(get: { b.wrappedValue },
                                          set: { b.wrappedValue = (($0 / step).rounded() * step * 1000).rounded() / 1000 }),
                           in: lo...hi)
                }
            case let .text(d, placeholder, multiline):
                VStack(alignment: .leading) {
                    titleLabel
                    if multiline {
                        TextEditor(text: model.string(key, d)).frame(minHeight: 80)
                    } else {
                        TextField(placeholder, text: model.string(key, d))
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                }
            case .custom(let id):
                CustomSettingRow(id: id, spec: spec)
            case .link(let id):
                SettingsLinkRow(id: id, spec: spec)
            }
        }
    }

    private var isLinkOrCustom: Bool {
        switch spec.kind { case .link, .custom: return true; default: return false }
    }
}

/// A string choice: swatches when the options are colours, segmented for a few options,
/// a menu otherwise; plus Android's eyedropper segment as a `ColorPicker` (Pro).
struct ChoiceControl: View {
    let spec: SettingSpec
    let key: String
    let def: String
    let options: [SettingOption]
    let customColour: Bool
    let title: AnyView
    @EnvironmentObject var model: AppModel

    var body: some View {
        let sel = model.string(key, def)
        VStack(alignment: .leading, spacing: 8) {
            if options.contains(where: { $0.swatch != nil }) {
                title
                SwatchRow(options: options, selection: sel.wrappedValue) { v in pick(v) }
                if customColour { customColourRow(sel) }
            } else if options.count <= 3 && options.allSatisfy({ $0.label.count <= 14 }) {
                title
                Picker(spec.title, selection: Binding(get: { sel.wrappedValue }, set: { pick($0) })) {
                    ForEach(options, id: \.value) { Text($0.label).tag($0.value) }
                }
                .pickerStyle(.segmented).labelsHidden()
            } else {
                Picker(selection: Binding(get: { sel.wrappedValue }, set: { pick($0) })) {
                    ForEach(options, id: \.value) { o in
                        if let s = o.symbol { Label(o.label, systemImage: s).tag(o.value) } else { Text(o.label).tag(o.value) }
                    }
                    if !options.contains(where: { $0.value == sel.wrappedValue }) {
                        Text(customLabel(sel.wrappedValue)).tag(sel.wrappedValue)
                    }
                } label: { title }
                .pickerStyle(.menu)
                if customColour { customColourRow(sel) }
            }
        }
    }

    private func customLabel(_ v: String) -> String { v.hasPrefix("#") ? "Custom \(v.uppercased())" : v }

    private func pick(_ v: String) {
        if ProPerks.requiresPro(spec, value: v), !model.proGate("Custom colours") { return }
        model.write(key, v)
    }

    @ViewBuilder private func customColourRow(_ sel: Binding<String>) -> some View {
        HStack {
            ColorPicker(selection: Binding(
                get: { Color(hex: sel.wrappedValue.hasPrefix("#") ? sel.wrappedValue : "#8E7BFF") },
                set: { c in
                    guard model.proGate("Custom colours") else { return }
                    model.write(key, UIColor(c).hexString)
                }), supportsOpacity: false) {
                HStack(spacing: 4) {
                    Text("Custom colour").font(.subheadline)
                    if !model.isPro { Image(systemName: "lock.fill").font(.caption).foregroundStyle(Theme.amber) }
                }
            }
            .disabled(!model.isPro)
            if !model.isPro {
                Button("Pro") { _ = model.proGate("Custom colours") }.font(.caption.bold()).buttonStyle(.bordered)
            }
        }
    }
}

struct SwatchRow: View {
    let options: [SettingOption]
    let selection: String
    let onPick: (String) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(options, id: \.value) { o in
                    let on = o.value.caseInsensitiveCompare(selection) == .orderedSame
                    Button { onPick(o.value) } label: {
                        VStack(spacing: 4) {
                            Circle().fill(Color(hex: o.swatch ?? "#444444"))
                                .frame(width: 30, height: 30)
                                .overlay(Circle().stroke(on ? Theme.accent : Color.white.opacity(0.15), lineWidth: on ? 3 : 1))
                            Text(o.label).font(.caption2).foregroundStyle(on ? Theme.accent : Theme.sub).lineLimit(1)
                        }
                        .frame(minWidth: 52)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(o.label)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(.vertical, 2)
        }
    }
}

/// `.link` rows: navigation to another screen.
struct SettingsLinkRow: View {
    let id: String
    let spec: SettingSpec
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router

    var body: some View {
        switch id {
        case "onboarding": Button(spec.title) { router.showOnboarding = true }
        case "systemLanguage":
            Button { SystemSettings.open() } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(spec.title)
                    Text("iOS sets each app's language in Settings › Clackpad › Language.").font(.caption).foregroundStyle(Theme.sub)
                }
            }
        case "workbench":
            Button {
                if model.proGate("The Audio Effects & Haptics Workbench") { router.push(.workbench) }
            } label: { linkLabel(locked: !model.isPro) }
        default:
            if let r = route { NavigationLink(value: r) { linkLabel(locked: false) } }
            else { Text(spec.title) }
        }
    }

    private var route: AppRoute? {
        switch id {
        case "dictate": return .dictate(saveAsNote: false)
        case "analytics": return .analytics
        case "fullAccess": return .fullAccess
        case "crashHistory": return .crashHistory
        case "pro": return .pro
        case "house": return .house
        case "licences": return .licences
        case "privacy": return .privacy
        default: return nil
        }
    }

    private func linkLabel(locked: Bool) -> some View {
        HStack {
            Text(spec.title).foregroundStyle(Theme.fg)
            if locked { Image(systemName: "lock.fill").font(.caption).foregroundStyle(Theme.amber) }
            Spacer()
            Image(systemName: "chevron.right").font(.caption).foregroundStyle(Theme.sub)
        }
    }
}
