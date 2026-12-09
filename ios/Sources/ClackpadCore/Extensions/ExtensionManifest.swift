import Foundation

/// Hard limits of the `clackpad-extension/1` format. Kotlin source: ExtensionManifest.kt (`ExtensionLimits`).
public enum ExtensionLimits {
    public static let SCHEMA = "clackpad-extension/1"
    public static let PACKAGE_MAX_BYTES = 5 * 1024 * 1024
    public static let MAX_ENTRIES = 200
    public static let MAX_ENTRY_BYTES = 5 * 1024 * 1024
    public static let MAX_UNPACKED_BYTES = 16 * 1024 * 1024
    public static let MAX_PATH_CHARS = 160
    public static let MANIFEST_MAX_BYTES = 256 * 1024
    public static let ICON_MAX_BYTES = 64 * 1024
    public static let MAX_PERMISSIONS = 16
    public static let MAX_NET_HOSTS = 8
    public static let MAX_CONFIG_FIELDS = 24
    public static let MAX_TOOLS_TABS = 4
    public static let MAX_ACTIONS = 32
    public static let MAX_UI_NODES = 60
    public static let MAX_UI_DEPTH = 3
    public static let MAX_LIST_ITEMS = 24
    public static let MAX_THEMES = 4
    public static let MAX_TEMPLATE_CHARS = 4000
    public static let MAX_PARAMS = 8
    public static let FORBIDDEN_EXTENSIONS: Set<String> = ["dex", "so", "apk", "jar", "class", "odex", "vdex", "aar", "oat", "art"]
    public static let URI_SCHEMES: Set<String> = ["obsidian", "logseq", "https", "mailto", "geo"]
}

/// Extension permissions. Kotlin source: ExtensionPermissions.kt (`ExtPerm`).
public enum ExtPerm {
    public static let TYPED_READ = "typed:read"
    public static let CLIPBOARD = "clipboard"
    public static let NOTES_WRITE = "notes:write"
    public static let FOLDER_WRITE = "folder:write"
    public static let SUGGESTIONS_SURFACE = "suggestions:surface"
    static let URI_PREFIX = "uri:"
    static let NET_PREFIX = "net:"
    public static let FIXED = [TYPED_READ, CLIPBOARD, NOTES_WRITE, FOLDER_WRITE, SUGGESTIONS_SURFACE]
    public static func isKnown(_ p: String) -> Bool {
        FIXED.contains(p) || (p.hasPrefix(URI_PREFIX) && ExtensionLimits.URI_SCHEMES.contains(String(p.dropFirst(URI_PREFIX.count)))) ||
            (p.hasPrefix(NET_PREFIX) && p.count > NET_PREFIX.count)
    }
    public static func uri(_ scheme: String) -> String { URI_PREFIX + scheme }
    public static func net(_ host: String) -> String { NET_PREFIX + host }
    public static func netHosts(_ perms: [String]) -> Set<String> {
        Set(perms.filter { $0.hasPrefix(NET_PREFIX) }.map { String($0.dropFirst(NET_PREFIX.count)) })
    }
    /// What the install sheet says about a permission (Android `describe` + its English strings).
    public static func describe(_ p: String) -> String {
        switch p {
        case TYPED_READ: return "Reads the text you just typed, when you tap its button"
        case CLIPBOARD: return "Reads or writes the clipboard, when you tap"
        case NOTES_WRITE: return "Creates notes in Notes"
        case FOLDER_WRITE: return "Writes files to a folder you choose"
        case SUGGESTIONS_SURFACE: return "Shows suggestions on the fret bars"
        default:
            if p.hasPrefix(URI_PREFIX) { return "Opens \(p.dropFirst(URI_PREFIX.count)): links in other apps" }
            if p.hasPrefix(NET_PREFIX) { return "Connects to \(p.dropFirst(NET_PREFIX.count)) (pages only)" }
            return "Unknown permission: \(p)"
        }
    }
    public static func isSensitive(_ p: String) -> Bool { p == TYPED_READ || p == CLIPBOARD || p.hasPrefix(NET_PREFIX) || p.hasPrefix(URI_PREFIX) }
}

/// Kotlin source: ExtensionManifest.kt (`ExtIssue`).
public struct ExtIssue: Equatable, CustomStringConvertible {
    public let path: String, message: String
    public init(_ path: String, _ message: String) { self.path = path; self.message = message }
    public var description: String { path.isEmpty ? message : "\(path): \(message)" }
}
/// Kotlin source: ExtensionManifest.kt (`ExtLocalized`).
public struct ExtLocalized: Equatable { public let name: String?, description: String? }
/// Kotlin source: ExtensionManifest.kt (`ConfigType`).
public enum ConfigType: String, CaseIterable {
    case toggle, choice, text, number, color, folder
    public var wire: String { rawValue }
    public static func of(_ s: String) -> ConfigType? { ConfigType(rawValue: s) }
}
/// Kotlin source: ExtensionManifest.kt (`ConfigChoice`).
public struct ConfigChoice: Equatable, Hashable { public let value: String, label: String }
/// One option of an extension. Kotlin source: ExtensionManifest.kt (`ConfigField`).
public struct ConfigField: Equatable {
    public let key: String, type: ConfigType, label: String
    public let defaultValue: String?
    public var choices: [ConfigChoice] = []
    public var min: Double? = nil, max: Double? = nil
    public var maxLength = 200
    public var template = false
}
/// Declarative tools-tab UI. Kotlin source: ExtensionManifest.kt (`UiNode`).
public indirect enum UiNode: Equatable {
    case text(text: String, style: String)
    case button(UiButton)
    case row([UiButton])
    case list([ListItem])
    case field(key: String, label: String, empty: String)
    case divider
}
/// Kotlin source: ExtensionManifest.kt (`UiNode.Button`).
public struct UiButton: Equatable { public let label: String, action: String; public let params: [String: String]; public let primary: Bool }
/// Kotlin source: ExtensionManifest.kt (`ListItem`).
public struct ListItem: Equatable { public let label: String, action: String; public let params: [String: String] }
/// Kotlin source: ExtensionManifest.kt (`ToolsTabSpec`).
public struct ToolsTabSpec: Equatable { public let id: String, title: String, icon: String; public let ui: [UiNode] }

/// A declared action. Kotlin source: ExtensionManifest.kt (`ActionSpec`).
public enum ActionSpec: Equatable {
    case insertText(id: String, label: String, quick: Bool, template: String)
    case openUri(id: String, label: String, quick: Bool, uriTemplate: String)
    case saveToFolder(id: String, label: String, quick: Bool, folderKey: String, fileName: String, template: String, append: Bool, appendKey: String?, appendIn: [String])
    case openSettings(id: String, label: String, quick: Bool)
    case share(id: String, label: String, quick: Bool, template: String, subject: String)
    case copy(id: String, label: String, quick: Bool, template: String)
    case launchPage(id: String, label: String, quick: Bool, page: String)

    public var id: String {
        switch self {
        case .insertText(let i, _, _, _), .openUri(let i, _, _, _), .openSettings(let i, _, _), .share(let i, _, _, _, _),
             .copy(let i, _, _, _), .launchPage(let i, _, _, _), .saveToFolder(let i, _, _, _, _, _, _, _, _): return i
        }
    }
    public var label: String {
        switch self {
        case .insertText(_, let l, _, _), .openUri(_, let l, _, _), .openSettings(_, let l, _), .share(_, let l, _, _, _),
             .copy(_, let l, _, _), .launchPage(_, let l, _, _), .saveToFolder(_, let l, _, _, _, _, _, _, _): return l
        }
    }
    public var quick: Bool {
        switch self {
        case .insertText(_, _, let q, _), .openUri(_, _, let q, _), .openSettings(_, _, let q), .share(_, _, let q, _, _),
             .copy(_, _, let q, _), .launchPage(_, _, let q, _), .saveToFolder(_, _, let q, _, _, _, _, _, _): return q
        }
    }
    public var typeName: String {
        switch self {
        case .insertText: return "insertText"
        case .openUri: return "openUri"
        case .saveToFolder: return "saveToFolder"
        case .share: return "share"
        case .copy: return "copyToClipboard"
        case .launchPage: return "launchExtensionPage"
        case .openSettings: return "openSettings"
        }
    }
}

/// A suggestion surface (the fret bars). Kotlin source: ExtensionManifest.kt (`SuggestionSurfaceSpec`).
public struct SuggestionSurfaceSpec: Equatable {
    public var surface: String
    public var fontSizeSp: Int
    public var colorRole: String
    public var maxCandidates: Int
    public var placement: [Int]
    public var gesture: String
    public var showOnLandscape: Bool
    public var acceptSource: String
    public var layout = "above-next-letter"
    public var keepStrip = true
    public var look = "plate"
    public var fromConfig: [String: String] = [:]

    public var replaceStrip: Bool { !keepStrip }
    public static let COLOR_ROLES: Set<String> = ["text", "accent", "dim"]
    public static let GESTURES: Set<String> = ["tap", "flick-up", "both"]
    public static let LAYOUTS: Set<String> = ["even", "above-next-letter"]
    public static let LOOKS: Set<String> = ["plate", "text"]
    public static let BINDABLE_ORDER = ["fontSize", "maxCandidates", "colorRole", "gesture", "layout", "look", "keepStrip", "showOnLandscape"]
    public static let BINDABLE: [String: ConfigType] = [
        "fontSize": .number, "maxCandidates": .number, "colorRole": .choice, "gesture": .choice, "layout": .choice,
        "look": .choice, "keepStrip": .toggle, "showOnLandscape": .toggle,
    ]

    /// The spec with option-bound fields read from the extension's current [config].
    public func resolved(_ config: [String: String]) -> SuggestionSurfaceSpec {
        func v(_ f: String) -> String? { fromConfig[f].flatMap { config[$0] } }
        func num(_ s: String?) -> Int? { s.flatMap(Double.init).flatMap { $0.isFinite ? Int($0) : nil } }
        var o = self
        if let n = num(v("fontSize")), (8...18).contains(n) { o.fontSizeSp = n }
        if let s = v("colorRole"), Self.COLOR_ROLES.contains(s) { o.colorRole = s }
        if let n = num(v("maxCandidates")), (1...5).contains(n) { o.maxCandidates = n }
        if let s = v("gesture"), Self.GESTURES.contains(s) { o.gesture = s }
        if let s = v("layout"), Self.LAYOUTS.contains(s) { o.layout = s }
        if let s = v("keepStrip") { o.keepStrip = s == "true" }
        if let s = v("look"), Self.LOOKS.contains(s) { o.look = s }
        if let s = v("showOnLandscape") { o.showOnLandscape = s == "true" }
        return o
    }
}

/// Kotlin source: ExtensionManifest.kt (`ThemeContribution`).
public struct ThemeContribution: Equatable { public let file: String?, inlineJson: String? }

/// A validated `extension.json`. Kotlin source: ExtensionManifest.kt (`ExtensionManifest`).
public struct ExtensionManifest: Equatable {
    public let id: String, name: String, version: String, author: String
    public let homepage: String?, license: String?
    public let description: String
    public let minClackpad: Int
    public let icon: String?
    public let permissions: [String]
    public let config: [ConfigField]
    public let i18n: [String: ExtLocalized]
    public let themes: [ThemeContribution]
    public let toolsTabs: [ToolsTabSpec]
    public let actions: [ActionSpec]
    public let suggestionSurfaces: [SuggestionSurfaceSpec]

    public var referencedFiles: [String] {
        (icon.map { [$0] } ?? []) + themes.compactMap(\.file) + actions.compactMap { if case .launchPage(_, _, _, let p) = $0 { return p }; return nil }
    }
    public func displayName(_ locale: String) -> String { localized(locale)?.name ?? name }
    public func displayDescription(_ locale: String) -> String { localized(locale)?.description ?? description }
    private func localized(_ locale: String) -> ExtLocalized? {
        let l = locale.replacingOccurrences(of: "_", with: "-")
        return i18n[l] ?? i18n[String(l.split(separator: "-", omittingEmptySubsequences: false).first ?? "")]
    }
    public func action(_ id: String) -> ActionSpec? { actions.first { $0.id == id } }
    public func field(_ key: String) -> ConfigField? { config.first { $0.key == key } }
}

/// Kotlin source: ExtensionManifest.kt (`ManifestResult`).
public struct ManifestResult {
    public let manifest: ExtensionManifest?, issues: [ExtIssue]
    public var ok: Bool { manifest != nil && issues.isEmpty }
}

/// Template syntax checks (`{{typed}}`, `{{config.key}}`, sections). Kotlin source: ExtensionManifest.kt (`ExtTemplate`).
public enum ExtTemplate {
    public static let SIMPLE_VARS: Set<String> = ["clipboard", "selection", "typed", "title", "date", "time", "datetime"]
    public static let RESTRICTED_VARS: Set<String> = ["title", "date", "time", "datetime"]
    static let tokenRe = DataText.regex("\\{\\{([^{}]*)\\}\\}")
    static let configVar = DataText.regex("config\\.([a-z][A-Za-z0-9_]{0,31})")
    static let paramVar = DataText.regex("param\\.([a-z][A-Za-z0-9_]{0,31})")
    static let sectionToken = DataText.regex("([#^/])config\\.([a-z][A-Za-z0-9_]{0,31})(?:=([A-Za-z0-9_-]{1,40}))?")

    static func trimWs(_ s: String) -> String {
        let ws: Set<UInt16> = [0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D]
        var u = Array(s.utf16)
        while let f = u.first, ws.contains(f) { u.removeFirst() }
        while let l = u.last, ws.contains(l) { u.removeLast() }
        return String(decoding: u, as: UTF16.self)
    }
    public static func tokens(_ template: String) -> [String] {
        DataText.all(tokenRe, template).map { trimWs(DataText.group($0, 1, template) ?? "") }
    }
    public static func isSection(_ t: String) -> Bool { if let f = t.first { return "#^/".contains(f) }; return false }

    static func full(_ re: NSRegularExpression, _ s: String) -> NSTextCheckingResult? {
        guard let m = DataText.first(re, s), m.range.location == 0, m.range.length == DataText.len(s), DataText.matches(re, s) else { return nil }
        return m
    }

    public static func restrictedProblems(_ template: String) -> [String] {
        var out = problems(template)
        for t in tokens(template) where !RESTRICTED_VARS.contains(t) && !DataText.matches(paramVar, t) {
            out.append("{{\(t)}} is not allowed in an option template (only title, date, time, datetime, param.*)")
        }
        return out
    }

    public static func problems(_ template: String) -> [String] {
        var out: [String] = []
        if DataText.len(template) > ExtensionLimits.MAX_TEMPLATE_CHARS { out.append("template longer than \(ExtensionLimits.MAX_TEMPLATE_CHARS) characters") }
        let stripped = DataText.replace(tokenRe, template, "")
        if stripped.contains("{{") || stripped.contains("}}") { out.append("unbalanced {{ }}") }
        var open: [String] = []
        for t in tokens(template) {
            if isSection(t) {
                guard let m = full(sectionToken, t) else {
                    out.append("bad section {{\(t)}} (use {{#config.key}}, {{#config.key=value}}, {{^config.key}} and {{/config.key}})"); continue
                }
                let g3 = DataText.group(m, 3, t) ?? ""
                let id = (DataText.group(m, 2, t) ?? "") + (g3.isEmpty ? "" : "=\(g3)")
                if DataText.group(m, 1, t) == "/" {
                    if open.last == id { open.removeLast() } else { out.append("{{/config.\(id)}} closes a section that is not open") }
                } else { open.append(id) }
                continue
            }
            if SIMPLE_VARS.contains(t) || DataText.matches(configVar, t) || DataText.matches(paramVar, t) { continue }
            out.append("unknown template variable {{\(t)}}")
        }
        if let last = open.last { out.append("section {{#config.\(last)}} is never closed") }
        return Array(out.prefix(8))
    }

    public static func configKeys(_ template: String) -> [String] {
        tokens(template).compactMap { t in
            if let m = full(configVar, t) { return DataText.group(m, 1, t) }
            if let m = full(sectionToken, t) { return DataText.group(m, 2, t) }
            return nil
        }
    }

    public static func requiredPermissions(_ template: String) -> Set<String> {
        var out = Set<String>()
        for t in tokens(template) {
            if t == "typed" || t == "selection" { out.insert(ExtPerm.TYPED_READ) }
            if t == "clipboard" { out.insert(ExtPerm.CLIPBOARD) }
        }
        return out
    }
}

/// Number printing as Java does it (`Number.toString()`), for option defaults.
enum DJJava {
    static func number(_ v: DJValue) -> String? {
        switch v {
        case .int(let i): return String(i)
        case .double(let d): return double(d)
        default: return nil
        }
    }
    static func double(_ d: Double) -> String {
        if d.isNaN { return "NaN" }
        if d.isInfinite { return d < 0 ? "-Infinity" : "Infinity" }
        if d == 0 { return d.sign == .minus ? "-0.0" : "0.0" }
        let a = abs(d)
        if a >= 1e-3 && a < 1e7 {
            let s = "\(d)"
            return s.contains(".") || s.contains("e") ? s : s + ".0"
        }
        let s = "\(d)"
        guard let e = s.firstIndex(where: { $0 == "e" || $0 == "E" }) else { return s }
        var mant = String(s[..<e]); var exp = String(s[s.index(after: e)...])
        if !mant.contains(".") { mant += ".0" }
        if exp.hasPrefix("+") { exp.removeFirst() }
        return mant + "E" + exp
    }
}

/// Validates `extension.json` against `clackpad-extension/1` (every rule, every message, same order as Android).
/// Kotlin source: ExtensionManifest.kt (`ExtensionManifestParser`).
public enum ExtensionManifestParser {
    static let idRe = DataText.regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
    static let semverRe = DataText.regex("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(-[0-9A-Za-z]+(\\.[0-9A-Za-z]+)*)?")
    static let keyRe = DataText.regex("[a-z][A-Za-z0-9_]{0,31}")
    static let localeRe = DataText.regex("[a-z]{2,3}(-[A-Z]{2})?")
    static let colorRe = DataText.regex("#[0-9A-Fa-f]{6}")
    static let itemIdRe = DataText.regex("[a-z][A-Za-z0-9_-]{0,31}")
    static let hostRe = DataText.regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+")
    static let TOP_KEYS: Set<String> = ["schema", "id", "name", "version", "author", "homepage", "license", "description", "minClackpad", "icon",
                                        "contributes", "permissions", "config", "i18n"]
    static let CONTRIB_KEYS: Set<String> = ["theme", "toolsTab", "action", "suggestionSurface", "settingsPage"]

    public static func parse(_ text: String, hostVersion: Int = Int.max) -> ManifestResult {
        if DataText.len(text) > ExtensionLimits.MANIFEST_MAX_BYTES { return ManifestResult(manifest: nil, issues: [ExtIssue("", "extension.json is larger than 256 KB")]) }
        let root: DJObject
        do { root = try DJParser.object(text) } catch {
            if case DJError.tooDeep = error { return ManifestResult(manifest: nil, issues: [ExtIssue("", "extension.json is nested too deeply")]) }
            return ManifestResult(manifest: nil, issues: [ExtIssue("", "extension.json is not valid JSON")])
        }
        return V(hostVersion).run(root)
    }

    private final class V {
        let hostVersion: Int
        var issues: [ExtIssue] = []
        var nodes = 0
        init(_ h: Int) { hostVersion = h }
        func err(_ path: String, _ msg: String) { issues.append(ExtIssue(path, msg)) }

        func str(_ o: DJObject, _ k: String, _ path: String, _ max: Int, _ required: Bool = true) -> String? {
            guard let v = o[k], !v.isNull else { if required { err("\(path)\(k)", "is required") }; return nil }
            guard let s = v.stringValue else { err("\(path)\(k)", "must be a string"); return nil }
            if DataChars.trim(s).isEmpty && required { err("\(path)\(k)", "must not be empty"); return nil }
            if DataText.len(s) > max { err("\(path)\(k)", "longer than \(max) characters"); return nil }
            if s.utf16.contains(where: { $0 < 0x20 && $0 != 0x0A }) { err("\(path)\(k)", "contains control characters"); return nil }
            return s
        }
        func unknownKeys(_ o: DJObject, _ allowed: Set<String>, _ path: String) {
            for k in o.keys where !allowed.contains(k) { err(path.isEmpty ? k : "\(path).\(k)", "unknown key") }
        }
        @discardableResult
        func path(_ p: String, _ whereP: String) -> Bool {
            let bad = p.isEmpty || DataText.len(p) > ExtensionLimits.MAX_PATH_CHARS || p.hasPrefix("/") || p.contains("\\") ||
                p.split(separator: "/", omittingEmptySubsequences: false).contains { $0 == ".." || $0 == "." || $0.isEmpty } ||
                p.utf16.contains { $0 < 0x20 || $0 == 0x3A }
            if bad { err(whereP, "is not a safe relative path inside the package") }
            return !bad
        }

        func run(_ o: DJObject) -> ManifestResult {
            unknownKeys(o, TOP_KEYS, "")
            let schema = str(o, "schema", "", 40)
            if let schema, schema != ExtensionLimits.SCHEMA { err("schema", "must be \"\(ExtensionLimits.SCHEMA)\"") }
            let id = str(o, "id", "", 64)
            if let id, !DataText.matches(idRe, id) { err("id", "must be reverse-DNS in lower case, e.g. com.example.hello") }
            let name = str(o, "name", "", 40)
            let version = str(o, "version", "", 32)
            if let version, !DataText.matches(semverRe, version) { err("version", "must be semver, e.g. 1.2.0 (no build metadata)") }
            let author = str(o, "author", "", 60)
            let homepage = str(o, "homepage", "", 200, false)
            if let homepage, !homepage.hasPrefix("https://") { err("homepage", "must be an https:// URL") }
            let license = str(o, "license", "", 40, false)
            let description = str(o, "description", "", 140)
            var minVer = 1
            if !o.has("minClackpad") { err("minClackpad", "is required") } else {
                if let m = DJNum.jint(o["minClackpad"]), m >= 1 {
                    minVer = m
                    if m > hostVersion { err("minClackpad", "needs Clackpad build \(m) or newer (this is \(hostVersion))") }
                } else { err("minClackpad", "must be a positive integer (a Clackpad versionCode)") }
            }
            let icon = str(o, "icon", "", ExtensionLimits.MAX_PATH_CHARS, false)
            if let icon, path(icon, "icon"), !icon.hasSuffix(".png") { err("icon", "must be a .png file") }
            let perms = permissions(o)
            var config: [ConfigField] = []
            if let a = o.optArray("config") { configFields(a, "config", &config) }
            if o.has("config") && o.optArray("config") == nil { err("config", "must be an array") }
            let i18n = self.i18n(o)
            var themes: [ThemeContribution] = [], tabs: [ToolsTabSpec] = [], actions: [ActionSpec] = [], surfaces: [SuggestionSurfaceSpec] = []
            if let c = o.optObject("contributes") {
                unknownKeys(c, CONTRIB_KEYS, "contributes")
                if let a = arr(c, "theme", "contributes.theme", ExtensionLimits.MAX_THEMES) {
                    for (i, v) in a.enumerated() { theme(v.objectValue, "contributes.theme[\(i)]", &themes) }
                }
                if let sp = c.optObject("settingsPage") {
                    unknownKeys(sp, ["title", "fields"], "contributes.settingsPage")
                    if let f = sp.optArray("fields") { configFields(f, "contributes.settingsPage.fields", &config) }
                    else { err("contributes.settingsPage.fields", "is required and must be an array") }
                } else if c.has("settingsPage") { err("contributes.settingsPage", "must be an object") }
                if config.count > ExtensionLimits.MAX_CONFIG_FIELDS { err("config", "more than \(ExtensionLimits.MAX_CONFIG_FIELDS) fields") }
                if let a = arr(c, "action", "contributes.action", ExtensionLimits.MAX_ACTIONS) {
                    for (i, v) in a.enumerated() { action(v.objectValue, "contributes.action[\(i)]", &actions) }
                }
                if let a = arr(c, "toolsTab", "contributes.toolsTab", ExtensionLimits.MAX_TOOLS_TABS) {
                    for (i, v) in a.enumerated() { tab(v.objectValue, "contributes.toolsTab[\(i)]", &tabs) }
                }
                if let a = arr(c, "suggestionSurface", "contributes.suggestionSurface", 4) {
                    for (i, v) in a.enumerated() { surface(v.objectValue, "contributes.suggestionSurface[\(i)]", &surfaces) }
                }
                if themes.isEmpty && tabs.isEmpty && actions.isEmpty && surfaces.isEmpty && config.isEmpty && issues.isEmpty {
                    err("contributes", "declares nothing: add at least one contribution")
                }
            } else { err("contributes", "is required and must be an object") }
            crossCheck(perms, config, actions, tabs, surfaces)
            guard issues.isEmpty, let id, let name, let version, let author, let description else { return ManifestResult(manifest: nil, issues: issues) }
            return ManifestResult(manifest: ExtensionManifest(id: id, name: name, version: version, author: author, homepage: homepage, license: license,
                                                              description: description, minClackpad: minVer, icon: icon, permissions: perms, config: config,
                                                              i18n: i18n, themes: themes, toolsTabs: tabs, actions: actions, suggestionSurfaces: surfaces),
                                  issues: issues)
        }

        func arr(_ o: DJObject, _ k: String, _ path: String, _ max: Int) -> [DJValue]? {
            guard o.has(k) else { return nil }
            guard let a = o.optArray(k) else { err(path, "must be an array"); return nil }
            if a.count > max { err(path, "more than \(max) entries"); return nil }
            return a
        }

        func permissions(_ o: DJObject) -> [String] {
            guard o.has("permissions") else { return [] }
            guard let a = o.optArray("permissions") else { err("permissions", "must be an array"); return [] }
            if a.count > ExtensionLimits.MAX_PERMISSIONS { err("permissions", "more than \(ExtensionLimits.MAX_PERMISSIONS) entries") }
            var out: [String] = []
            var hosts = 0
            for (i, v) in a.enumerated() {
                guard let p = v.stringValue else { err("permissions[\(i)]", "must be a string"); continue }
                if !ExtPerm.isKnown(p) { err("permissions[\(i)]", "unknown permission \"\(p)\""); continue }
                if p.hasPrefix("net:") { hosts += 1; if hosts > ExtensionLimits.MAX_NET_HOSTS { err("permissions[\(i)]", "more than \(ExtensionLimits.MAX_NET_HOSTS) net hosts") } }
                if out.contains(p) { err("permissions[\(i)]", "duplicate permission \"\(p)\"") } else { out.append(p) }
            }
            return out
        }

        func i18n(_ o: DJObject) -> [String: ExtLocalized] {
            guard o.has("i18n") else { return [:] }
            guard let m = o.optObject("i18n") else { err("i18n", "must be an object"); return [:] }
            var out: [String: ExtLocalized] = [:]
            for loc in m.keys {
                if !DataText.matches(localeRe, loc) { err("i18n.\(loc)", "is not a locale tag like es or pt-BR"); continue }
                guard let e = m.optObject(loc) else { err("i18n.\(loc)", "must be an object"); continue }
                unknownKeys(e, ["name", "description"], "i18n.\(loc)")
                out[loc] = ExtLocalized(name: str(e, "name", "i18n.\(loc).", 40, false), description: str(e, "description", "i18n.\(loc).", 140, false))
            }
            return out
        }

        func configFields(_ a: [DJValue], _ path: String, _ out: inout [ConfigField]) {
            for (i, v) in a.enumerated() {
                let p = "\(path)[\(i)]"
                guard let f = v.objectValue else { err(p, "must be an object"); continue }
                unknownKeys(f, ["key", "type", "label", "default", "options", "min", "max", "maxLength", "template"], p)
                let key = str(f, "key", "\(p).", 32)
                if let key, !DataText.matches(keyRe, key) { err("\(p).key", "must match [a-z][A-Za-z0-9_]{0,31}") }
                if let key, out.contains(where: { $0.key == key }) { err("\(p).key", "duplicate config key \"\(key)\"") }
                let typeS = str(f, "type", "\(p).", 16)
                let type = typeS.flatMap(ConfigType.of)
                if let typeS, type == nil { err("\(p).type", "unknown field type \"\(typeS)\"") }
                let label = str(f, "label", "\(p).", 40)
                guard let key, let type, let label else { continue }
                var def: String?
                if let d = f["default"] {
                    switch type {
                    case .toggle: if let b = d.boolValue { def = b ? "true" : "false" } else { err("\(p).default", "must be true or false") }
                    case .number: if let n = DJJava.number(d) { def = n } else { err("\(p).default", "must be a number") }
                    case .color: if let s = d.stringValue, DataText.matches(colorRe, s) { def = s } else { err("\(p).default", "must be #RRGGBB") }
                    case .folder: err("\(p).default", "a folder has no default (the user picks it)")
                    default: if let s = d.stringValue, DataText.len(s) <= 500 { def = s } else { err("\(p).default", "must be a string of at most 500 characters") }
                    }
                }
                var choices: [ConfigChoice] = []
                if type == .choice {
                    let opts = f.optArray("options")
                    if let opts, !opts.isEmpty, opts.count <= 24 {
                        for (j, ov) in opts.enumerated() {
                            guard let oo = ov.objectValue else { err("\(p).options[\(j)]", "must be an object"); continue }
                            unknownKeys(oo, ["value", "label"], "\(p).options[\(j)]")
                            let v = str(oo, "value", "\(p).options[\(j)].", 40), l = str(oo, "label", "\(p).options[\(j)].", 40)
                            if let v, let l { choices.append(ConfigChoice(value: v, label: l)) }
                        }
                    } else { err("\(p).options", "a choice needs 1 to 24 options") }
                    if let def, !choices.contains(where: { $0.value == def }) { err("\(p).default", "is not one of the options") }
                } else if f.has("options") { err("\(p).options", "only a choice has options") }
                var mn: Double?, mx: Double?
                if type == .number {
                    if f.has("min") { if let n = f["min"]?.doubleValue { mn = n } else { err("\(p).min", "must be a number") } }
                    if f.has("max") { if let n = f["max"]?.doubleValue { mx = n } else { err("\(p).max", "must be a number") } }
                    if let lo = mn, let hi = mx, lo > hi { err("\(p).min", "is greater than max") }
                    if let d = def.flatMap(Double.init), (mn.map { d < $0 } ?? false) || (mx.map { d > $0 } ?? false) { err("\(p).default", "is outside min..max") }
                } else if f.has("min") || f.has("max") { err("\(p).min", "only a number has min/max") }
                var maxLength = 200
                if f.has("maxLength") {
                    let ml = DJNum.jint(f["maxLength"])
                    if type != .text { err("\(p).maxLength", "only a text field has maxLength") }
                    else if let ml, ml >= 1, ml <= 500 { maxLength = ml }
                    else { err("\(p).maxLength", "must be 1 to 500") }
                }
                if let def, type == .text, DataText.len(def) > maxLength { err("\(p).default", "longer than maxLength") }
                var isTemplate = false
                if f.has("template") {
                    let tv = f["template"]?.boolValue
                    if type != .text { err("\(p).template", "only a text field can be a template") }
                    else if let tv {
                        isTemplate = tv
                        if tv, let def { for pr in ExtTemplate.restrictedProblems(def) { err("\(p).default", pr) } }
                    } else { err("\(p).template", "must be true or false") }
                }
                out.append(ConfigField(key: key, type: type, label: label, defaultValue: def, choices: choices, min: mn, max: mx, maxLength: maxLength, template: isTemplate))
            }
        }

        func theme(_ t: DJObject?, _ p: String, _ out: inout [ThemeContribution]) {
            guard let t else { err(p, "must be an object"); return }
            unknownKeys(t, ["file", "pack"], p)
            let file = str(t, "file", "\(p).", ExtensionLimits.MAX_PATH_CHARS, false)
            let pack = t.optObject("pack")
            if (file == nil) == (pack == nil) { err(p, "give exactly one of file (a path to a clackpad-theme/1 JSON in the package) or pack (the theme inline)"); return }
            if let file {
                if path(file, "\(p).file"), !file.hasSuffix(".json") { err("\(p).file", "must be a .json file") }
                out.append(ThemeContribution(file: file, inlineJson: nil))
            } else if let pack {
                let json = DJWriter.write(pack)
                if pack.optString("format") != ThemeLimits.FORMAT { err("\(p).pack.format", "must be \"clackpad-theme/1\"") }
                else {
                    let r = ThemeParser.parseJson(json)
                    if r.pack == nil { err("\(p).pack", "not a valid clackpad-theme/1 pack: \(r.errors.first ?? "invalid")") }
                }
                out.append(ThemeContribution(file: nil, inlineJson: json))
            }
        }

        func params(_ o: DJObject, _ p: String) -> [String: String] {
            guard let ps = o.optObject("params") else { if o.has("params") { err("\(p).params", "must be an object") }; return [:] }
            if ps.keys.count > ExtensionLimits.MAX_PARAMS { err("\(p).params", "more than \(ExtensionLimits.MAX_PARAMS) params") }
            var out: [String: String] = [:]
            for (k, v) in ps.entries {
                if !DataText.matches(keyRe, k) { err("\(p).params.\(k)", "param names match [a-z][A-Za-z0-9_]{0,31}"); continue }
                if let s = v.stringValue, DataText.len(s) <= 200 { out[k] = s } else { err("\(p).params.\(k)", "must be a string of at most 200 characters") }
            }
            return out
        }

        func action(_ a: DJObject?, _ p: String, _ out: inout [ActionSpec]) {
            guard let a else { err(p, "must be an object"); return }
            let id = str(a, "id", "\(p).", 32)
            if let id, !DataText.matches(itemIdRe, id) { err("\(p).id", "must match [a-z][A-Za-z0-9_-]{0,31}") }
            if let id, out.contains(where: { $0.id == id }) { err("\(p).id", "duplicate action id \"\(id)\"") }
            let type = str(a, "type", "\(p).", 24)
            let label = str(a, "label", "\(p).", 40, false) ?? (id ?? "")
            let quick = a.optBoolean("quick", false)
            func tmpl(_ k: String, _ required: Bool = true) -> String? {
                guard let t = str(a, k, "\(p).", ExtensionLimits.MAX_TEMPLATE_CHARS, required) else { return nil }
                for pr in ExtTemplate.problems(t) { err("\(p).\(k)", pr) }
                return t
            }
            guard let id, let type else { return }
            let common: Set<String> = ["id", "type", "label", "quick"]
            switch type {
            case "insertText":
                unknownKeys(a, common.union(["template"]), p)
                if let t = tmpl("template") { out.append(.insertText(id: id, label: label, quick: quick, template: t)) }
            case "openUri":
                unknownKeys(a, common.union(["uriTemplate"]), p)
                if let t = tmpl("uriTemplate") { out.append(.openUri(id: id, label: label, quick: quick, uriTemplate: t)) }
            case "copyToClipboard":
                unknownKeys(a, common.union(["template"]), p)
                if let t = tmpl("template") { out.append(.copy(id: id, label: label, quick: quick, template: t)) }
            case "share":
                unknownKeys(a, common.union(["template", "subject"]), p)
                let t = tmpl("template"); let s = str(a, "subject", "\(p).", 100, false) ?? ""
                if !s.isEmpty { for pr in ExtTemplate.problems(s) { err("\(p).subject", pr) } }
                if let t { out.append(.share(id: id, label: label, quick: quick, template: t, subject: s)) }
            case "saveToFolder":
                unknownKeys(a, common.union(["folder", "fileName", "template", "mode", "appendWhen"]), p)
                let folder = str(a, "folder", "\(p).", 32)
                let fn = tmpl("fileName", false) ?? "{{title}}.md"
                let t = tmpl("template")
                let mode = str(a, "mode", "\(p).", 10, false) ?? "create"
                if mode != "append" && mode != "create" { err("\(p).mode", "must be append or create") }
                var aKey: String?; var aIn: [String] = []
                if a.has("appendWhen") {
                    if let aw = a.optObject("appendWhen") {
                        unknownKeys(aw, ["config", "in"], "\(p).appendWhen")
                        if a.has("mode") { err("\(p).appendWhen", "use either mode or appendWhen, not both") }
                        aKey = str(aw, "config", "\(p).appendWhen.", 32)
                        if let ia = aw.optArray("in"), !ia.isEmpty, ia.count <= 24 {
                            aIn = ia.enumerated().compactMap { i, v in
                                if let s = v.stringValue, (1...40).contains(DataText.len(s)) { return s }
                                err("\(p).appendWhen.in[\(i)]", "must be a short string"); return nil
                            }
                        } else { err("\(p).appendWhen.in", "1 to 24 option values") }
                    } else { err("\(p).appendWhen", "must be an object {\"config\": key, \"in\": [values]}") }
                }
                if let folder, let t {
                    out.append(.saveToFolder(id: id, label: label, quick: quick, folderKey: folder, fileName: fn, template: t, append: mode == "append", appendKey: aKey, appendIn: aIn))
                }
            case "openSettings":
                unknownKeys(a, common, p)
                out.append(.openSettings(id: id, label: label, quick: quick))
            case "launchExtensionPage":
                unknownKeys(a, common.union(["page"]), p)
                if let pg = str(a, "page", "\(p).", ExtensionLimits.MAX_PATH_CHARS), path(pg, "\(p).page") {
                    if !pg.hasSuffix(".html") { err("\(p).page", "must be an .html file in the package") } else { out.append(.launchPage(id: id, label: label, quick: quick, page: pg)) }
                }
            default: err("\(p).type", "unknown action type \"\(type)\"")
            }
        }

        func btn(_ b: DJObject?, _ p: String) -> UiButton? {
            guard let b else { err(p, "must be an object"); return nil }
            unknownKeys(b, ["type", "label", "action", "params", "primary"], p)
            let label = str(b, "label", "\(p).", 40), action = str(b, "action", "\(p).", 32)
            guard let label, let action else { return nil }
            return UiButton(label: label, action: action, params: params(b, p), primary: b.optBoolean("primary", false))
        }

        func node(_ n: DJObject?, _ p: String, _ depth: Int) -> UiNode? {
            guard let n else { err(p, "must be an object"); return nil }
            nodes += 1
            if nodes > ExtensionLimits.MAX_UI_NODES { if nodes == ExtensionLimits.MAX_UI_NODES + 1 { err(p, "more than \(ExtensionLimits.MAX_UI_NODES) UI elements") }; return nil }
            if depth > ExtensionLimits.MAX_UI_DEPTH { err(p, "nested deeper than \(ExtensionLimits.MAX_UI_DEPTH)"); return nil }
            guard let type = str(n, "type", "\(p).", 12) else { return nil }
            switch type {
            case "text":
                unknownKeys(n, ["type", "text", "style"], p)
                let t = str(n, "text", "\(p).", 400); let s = str(n, "style", "\(p).", 8, false) ?? "body"
                if !["title", "body", "caption"].contains(s) { err("\(p).style", "must be title, body or caption") }
                return t.map { .text(text: $0, style: s) }
            case "button": return btn(n, p).map { .button($0) }
            case "row":
                unknownKeys(n, ["type", "children"], p)
                guard let ch = n.optArray("children"), !ch.isEmpty, ch.count <= 3 else { err("\(p).children", "a row holds 1 to 3 buttons"); return nil }
                var bs: [UiButton] = []
                for (i, c) in ch.enumerated() {
                    guard let cj = c.objectValue, cj.optString("type") == "button" else { err("\(p).children[\(i)]", "a row holds only buttons"); continue }
                    if let b = btn(cj, "\(p).children[\(i)]") { bs.append(b) }
                }
                return .row(bs)
            case "list":
                unknownKeys(n, ["type", "items"], p)
                guard let its = n.optArray("items"), !its.isEmpty, its.count <= ExtensionLimits.MAX_LIST_ITEMS else {
                    err("\(p).items", "a list holds 1 to \(ExtensionLimits.MAX_LIST_ITEMS) items"); return nil
                }
                var li: [ListItem] = []
                for (i, v) in its.enumerated() {
                    guard let ij = v.objectValue else { err("\(p).items[\(i)]", "must be an object"); continue }
                    unknownKeys(ij, ["label", "action", "params"], "\(p).items[\(i)]")
                    let l = str(ij, "label", "\(p).items[\(i)].", 60), a = str(ij, "action", "\(p).items[\(i)].", 32)
                    if let l, let a { li.append(ListItem(label: l, action: a, params: params(ij, "\(p).items[\(i)]"))) }
                }
                return .list(li)
            case "field":
                unknownKeys(n, ["type", "config", "label", "empty"], p)
                let k = str(n, "config", "\(p).", 32), l = str(n, "label", "\(p).", 40)
                let em = str(n, "empty", "\(p).", 40, false) ?? ""
                if let k, let l { return .field(key: k, label: l, empty: em) }
                return nil
            case "divider":
                unknownKeys(n, ["type"], p)
                return .divider
            default:
                err("\(p).type", "unknown UI element \"\(type)\""); return nil
            }
        }

        func tab(_ t: DJObject?, _ p: String, _ out: inout [ToolsTabSpec]) {
            guard let t else { err(p, "must be an object"); return }
            unknownKeys(t, ["id", "title", "icon", "ui"], p)
            let id = str(t, "id", "\(p).", 32)
            if let id, !DataText.matches(itemIdRe, id) { err("\(p).id", "must match [a-z][A-Za-z0-9_-]{0,31}") }
            if let id, out.contains(where: { $0.id == id }) { err("\(p).id", "duplicate tab id \"\(id)\"") }
            let title = str(t, "title", "\(p).", 14)
            let icon = str(t, "icon", "\(p).", 4)
            guard let ui = t.optArray("ui"), !ui.isEmpty else { err("\(p).ui", "is required: a non-empty array of UI elements"); return }
            nodes = 0
            var list: [UiNode] = []
            for (i, v) in ui.enumerated() { if let n = node(v.objectValue, "\(p).ui[\(i)]", 1) { list.append(n) } }
            if let id, let title, let icon { out.append(ToolsTabSpec(id: id, title: title, icon: icon, ui: list)) }
        }

        func surface(_ s: DJObject?, _ p: String, _ out: inout [SuggestionSurfaceSpec]) {
            guard let s else { err(p, "must be an object"); return }
            unknownKeys(s, ["surface", "fontSize", "colorRole", "maxCandidates", "placement", "gesture", "showOnLandscape", "acceptSource", "layout", "keepStrip", "fromConfig", "replaceStrip", "look"], p)
            let surface = str(s, "surface", "\(p).", 16)
            if let surface, surface != "frets" { err("\(p).surface", "the only surface is \"frets\"") }
            let fs = s.has("fontSize") ? DJNum.jint(s["fontSize"]) : 12
            if fs == nil || fs! < 8 || fs! > 18 { err("\(p).fontSize", "must be an integer 8 to 18 (sp)") }
            let role = str(s, "colorRole", "\(p).", 10, false) ?? "text"
            if !SuggestionSurfaceSpec.COLOR_ROLES.contains(role) { err("\(p).colorRole", "must be text, accent or dim") }
            let mc = s.has("maxCandidates") ? DJNum.jint(s["maxCandidates"]) : 3
            if mc == nil || mc! < 1 || mc! > 5 { err("\(p).maxCandidates", "must be an integer 1 to 5") }
            var placement: [Int] = []
            let pa = s.optArray("placement")
            if s.has("placement") && pa == nil { err("\(p).placement", "must be an array of fret numbers") }
            if let pa {
                for (i, v) in pa.enumerated() {
                    if let n = DJNum.jint(v), n >= 0, n <= 2 {
                        if placement.contains(n) { err("\(p).placement[\(i)]", "duplicate fret \(n)") } else { placement.append(n) }
                    } else { err("\(p).placement[\(i)]", "a fret number is 0, 1 or 2 (top to bottom)") }
                }
            } else { placement = [0, 1, 2] }
            let gesture = str(s, "gesture", "\(p).", 10, false) ?? "tap"
            if !SuggestionSurfaceSpec.GESTURES.contains(gesture) { err("\(p).gesture", "must be tap, flick-up or both") }
            let land: Bool? = s.has("showOnLandscape") ? s["showOnLandscape"]?.boolValue : true
            if land == nil { err("\(p).showOnLandscape", "must be true or false") }
            let src = str(s, "acceptSource", "\(p).", 10, false) ?? "host"
            if src != "host" { err("\(p).acceptSource", "must be \"host\": the keyboard supplies the candidates, extensions never do") }
            let keep0 = s["keepStrip"], rep0 = s["replaceStrip"]
            if let keep0, keep0.boolValue == nil { err("\(p).keepStrip", "must be true or false") }
            if let rep0, rep0.boolValue == nil { err("\(p).replaceStrip", "must be true or false") }
            if let k = keep0?.boolValue, let r = rep0?.boolValue, k == r {
                err("\(p).replaceStrip", "contradicts keepStrip (replaceStrip is the inverse of keepStrip: say one, or make them opposite)")
            }
            let keep = keep0?.boolValue ?? rep0?.boolValue.map { !$0 } ?? true
            let layout = str(s, "layout", "\(p).", 20, false) ?? "above-next-letter"
            if !SuggestionSurfaceSpec.LAYOUTS.contains(layout) { err("\(p).layout", "must be even or above-next-letter") }
            let look = str(s, "look", "\(p).", 10, false) ?? "plate"
            if !SuggestionSurfaceSpec.LOOKS.contains(look) { err("\(p).look", "must be plate or text") }
            var bind: [String: String] = [:]
            if s.has("fromConfig") {
                if let fc = s.optObject("fromConfig") {
                    for (k, v) in fc.entries {
                        if SuggestionSurfaceSpec.BINDABLE[k] == nil {
                            err("\(p).fromConfig.\(k)", "cannot be driven by an option (one of: \(SuggestionSurfaceSpec.BINDABLE_ORDER.joined(separator: ", ")))"); continue
                        }
                        if let sv = v.stringValue, DataText.matches(keyRe, sv) { bind[k] = sv } else { err("\(p).fromConfig.\(k)", "must be a config key") }
                    }
                } else { err("\(p).fromConfig", "must be an object {surface field: config key}") }
            }
            if surface == "frets", let fs, let mc, let land {
                out.append(SuggestionSurfaceSpec(surface: "frets", fontSizeSp: fs, colorRole: role, maxCandidates: mc, placement: placement.sorted(),
                                                 gesture: gesture, showOnLandscape: land, acceptSource: src, layout: layout, keepStrip: keep, look: look, fromConfig: bind))
            }
        }

        func crossCheck(_ perms: [String], _ config: [ConfigField], _ actions: [ActionSpec], _ tabs: [ToolsTabSpec], _ surfaces: [SuggestionSurfaceSpec]) {
            let have = Set(perms)
            func need(_ p: String, _ path: String, _ why: String) { if !have.contains(p) { err(path, "\(why) needs the \"\(p)\" permission") } }
            func checkTemplate(_ t: String, _ path: String) {
                for p in ExtTemplate.requiredPermissions(t).sorted() { need(p, path, "this template") }
                for k in ExtTemplate.configKeys(t) where !config.contains(where: { $0.key == k }) { err(path, "{{config.\(k)}} names a config field that does not exist") }
            }
            for (i, a) in actions.enumerated() {
                let p = "contributes.action[\(i)]"
                switch a {
                case .insertText(_, _, _, let t): checkTemplate(t, "\(p).template")
                case .copy(_, _, _, let t): need(ExtPerm.CLIPBOARD, p, "copyToClipboard"); checkTemplate(t, "\(p).template")
                case .share(_, _, _, let t, let s): checkTemplate(t, "\(p).template"); checkTemplate(s, "\(p).subject")
                case .openUri(_, _, _, let u):
                    checkTemplate(u, "\(p).uriTemplate")
                    let colon = u.firstIndex(of: ":")
                    let scheme = colon.map { String(u[..<$0]).lowercased() } ?? ""
                    if colon == nil || colon == u.startIndex || scheme.contains("{{") || !ExtensionLimits.URI_SCHEMES.contains(scheme) {
                        err("\(p).uriTemplate", "must start with a literal scheme from: \(ExtensionLimits.URI_SCHEMES.sorted().joined(separator: ", "))")
                    } else { need("uri:\(scheme)", "\(p).uriTemplate", "a \(scheme): link") }
                case .saveToFolder(_, _, _, let folderKey, let fileName, let t, _, _, _):
                    need(ExtPerm.FOLDER_WRITE, p, "saveToFolder")
                    checkTemplate(t, "\(p).template"); checkTemplate(fileName, "\(p).fileName")
                    if config.first(where: { $0.key == folderKey })?.type != .folder {
                        err("\(p).folder", "must name a config field of type folder (\"\(folderKey)\" is not one)")
                    }
                case .launchPage, .openSettings: break
                }
                if case .saveToFolder(_, _, _, _, _, _, _, let appendKey?, let appendIn) = a {
                    if let f = config.first(where: { $0.key == appendKey }), f.type == .choice {
                        for v in appendIn where !f.choices.contains(where: { $0.value == v }) { err("\(p).appendWhen.in", "\"\(v)\" is not an option of \(appendKey)") }
                    } else { err("\(p).appendWhen.config", "must name a choice option (\"\(appendKey)\" is not one)") }
                }
            }
            let actionIds = Set(actions.map(\.id))
            func checkAction(_ id: String, _ path: String) { if !actionIds.contains(id) { err(path, "unknown action \"\(id)\"") } }
            for (ti, t) in tabs.enumerated() {
                for (i, n) in t.ui.enumerated() {
                    let path = "contributes.toolsTab[\(ti)].ui[\(i)]"
                    switch n {
                    case .button(let b): checkAction(b.action, "\(path).action")
                    case .row(let bs): for (j, b) in bs.enumerated() { checkAction(b.action, "\(path).children[\(j)].action") }
                    case .list(let items): for (j, b) in items.enumerated() { checkAction(b.action, "\(path).items[\(j)].action") }
                    case .field(let key, _, _): if !config.contains(where: { $0.key == key }) { err("\(path).config", "names a config field that does not exist") }
                    default: break
                    }
                }
            }
            if !surfaces.isEmpty { need(ExtPerm.SUGGESTIONS_SURFACE, "contributes.suggestionSurface", "a suggestion surface") }
            for (si, sp) in surfaces.enumerated() {
                for field in SuggestionSurfaceSpec.BINDABLE_ORDER {
                    guard let key = sp.fromConfig[field] else { continue }
                    let path = "contributes.suggestionSurface[\(si)].fromConfig.\(field)"
                    let want = SuggestionSurfaceSpec.BINDABLE[field]!
                    guard let cf = config.first(where: { $0.key == key }) else { err(path, "names a config field that does not exist"); continue }
                    if cf.type != want { err(path, "needs a \(want.wire) option (\"\(key)\" is \(cf.type.wire))") }
                    else if cf.type == .choice {
                        let ok: Set<String> = field == "colorRole" ? SuggestionSurfaceSpec.COLOR_ROLES : field == "gesture" ? SuggestionSurfaceSpec.GESTURES
                            : field == "look" ? SuggestionSurfaceSpec.LOOKS : SuggestionSurfaceSpec.LAYOUTS
                        for c in cf.choices where !ok.contains(c.value) { err(path, "option value \"\(c.value)\" is not valid for \(field)") }
                    }
                }
            }
            for p in perms {
                if p.hasPrefix("uri:") {
                    let s = String(p.dropFirst(4))
                    if !ExtensionLimits.URI_SCHEMES.contains(s) { err("permissions", "uri:\(s) is not an allowed scheme") }
                }
                if p.hasPrefix("net:") && !DataText.matches(hostRe, String(p.dropFirst(4))) { err("permissions", "\(p) is not a plain host name (no wildcards, ports or paths)") }
            }
        }
    }
}
