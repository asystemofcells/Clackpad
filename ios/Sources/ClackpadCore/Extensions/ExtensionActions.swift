import Foundation

/// What the host hands an action for one explicit user gesture: the typed text and selection, read under the privacy
/// gate. `blocked` (a private field) means nothing was read. Kotlin source: ExtensionActions.kt (`ExtGestureContext`).
public struct ExtGestureContext {
    public let blocked: Bool, typed: String?, selection: String?
    public init(blocked: Bool, typed: String?, selection: String?) { self.blocked = blocked; self.typed = typed; self.selection = selection }
    public static let NONE = ExtGestureContext(blocked: false, typed: nil, selection: nil)
    public static let BLOCKED = ExtGestureContext(blocked: true, typed: nil, selection: nil)
}

/// Every side effect an action can have, behind a seam (the app/keyboard implements it; tests fake it).
/// Kotlin source: ExtensionActions.kt (`ExtActionEnv`).
public protocol ExtActionEnv: AnyObject {
    func clipboardText() -> String?
    func insertText(_ text: String) -> Bool
    func openUri(_ uri: String) -> Bool
    func saveToFolder(_ folderValue: String, fileName: String, content: String, append: Bool) -> Bool
    func share(_ text: String, subject: String) -> Bool
    func copy(_ text: String) -> Bool
    func launchPage(extId: String, page: String) -> Bool
    func openSettings(extId: String) -> Bool
    func nowMillis() -> Int64
    var timeZone: TimeZone { get }
}
public extension ExtActionEnv {
    func openSettings(extId: String) -> Bool { false }
    func nowMillis() -> Int64 { DataClock.nowMs() }
    var timeZone: TimeZone { .current }
}

/// Kotlin source: ExtensionActions.kt.
public enum ExtRefusal: String { case PRIVATE_FIELD, NO_PERMISSION, UNKNOWN_ACTION, NOTHING_TYPED, NO_FOLDER, BAD_URI, TOO_LONG }
/// Kotlin source: ExtensionActions.kt (`ActionResult`).
public enum ActionResult: Equatable { case done, refused(ExtRefusal), failed }
/// Kotlin source: ExtensionActions.kt.
public enum ExtEscape { case TEXT, URI, FILENAME }

/// `{{variable}}` expansion: one pass, no recursion; escaping by context; sections resolved first from options only.
/// Lengths are UTF-16 units like Kotlin. Kotlin source: ExtensionActions.kt (`ExtTemplateEngine`).
public enum ExtTemplateEngine {
    static let token = DataText.regex("\\{\\{([^{}]*)\\}\\}")
    static let section = DataText.regex("\\{\\{\\s*([#^/]config\\.[a-z][A-Za-z0-9_]{0,31}(?:=[A-Za-z0-9_-]{1,40})?)\\s*\\}\\}")
    public static let MAX_TEXT = 100_000
    public static let MAX_URI = 8_000

    public static func expand(_ template: String, _ escape: ExtEscape, _ resolve: (String) -> String?) -> String {
        let src = sections(template, resolve)
        let ns = src as NSString
        let sb = NSMutableString(string: "")
        var last = 0
        for m in DataText.all(token, src) {
            sb.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
            last = m.range.location + m.range.length
            if sb.length > MAX_TEXT { break }
            sb.append(self.escape(resolve(ExtTemplate.trimWs(ns.substring(with: m.range(at: 1)))) ?? "", escape))
            if sb.length > MAX_TEXT { break }
        }
        if sb.length <= MAX_TEXT { sb.append(ns.substring(from: last)) }
        return sb.length > MAX_TEXT + 1 ? sb.substring(to: MAX_TEXT + 1) : sb as String
    }

    private static func sections(_ template: String, _ resolve: (String) -> String?) -> String {
        if !template.contains("{{#") && !template.contains("{{^") { return template }
        let ns = template as NSString
        let sb = NSMutableString(string: "")
        var on: [Bool] = []
        var last = 0
        for m in DataText.all(section, template) {
            if on.allSatisfy({ $0 }) { sb.append(ns.substring(with: NSRange(location: last, length: m.range.location - last))) }
            last = m.range.location + m.range.length
            let tok = ns.substring(with: m.range(at: 1))
            if tok.hasPrefix("/") { if !on.isEmpty { on.removeLast() }; continue }
            let body = String(tok.dropFirst())
            let parts = body.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            let eq: String? = parts.count > 1 ? String(parts[1]) : nil
            let v = resolve(String(parts[0])) ?? ""
            let truth = eq != nil ? v == eq! : !v.isEmpty && v != "false"
            on.append(tok.hasPrefix("#") ? truth : !truth)
        }
        if on.allSatisfy({ $0 }) { sb.append(ns.substring(from: last)) }
        return sb as String
    }

    public static func escape(_ v: String, _ e: ExtEscape) -> String {
        switch e { case .TEXT: return v; case .URI: return uriEncode(v); case .FILENAME: return fileName(v) }
    }

    public static func uriEncode(_ s: String) -> String {
        let hex = Array("0123456789ABCDEF")
        var out = ""
        for c in s.utf8 {
            if (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || (c >= 48 && c <= 57) || c == 45 || c == 95 || c == 46 || c == 126 { out.append(Character(Unicode.Scalar(c))) }
            else { out.append("%"); out.append(hex[Int(c >> 4)]); out.append(hex[Int(c & 15)]) }
        }
        return out
    }

    private static func isHigh(_ u: UInt16) -> Bool { u >= 0xD800 && u <= 0xDBFF }
    private static func isLow(_ u: UInt16) -> Bool { u >= 0xDC00 && u <= 0xDFFF }
    private static let javaWs = DataText.regex("[ \\t\\n\\u000B\\f\\r]+")
    private static let reserved: Set<UInt16> = Set("/\\:*?\"<>|[]#^".utf16)

    /// A safe file name: no separators, reserved, control or invisible format characters; at most 80 UTF-16 units,
    /// keeping a short extension.
    public static func fileName(_ s: String) -> String {
        let u = Array(s.utf16)
        var o: [UInt16] = []
        o.reserveCapacity(u.count)
        for (i, ch) in u.enumerated() {
            let paired = (isHigh(ch) && i + 1 < u.count && isLow(u[i + 1])) || (isLow(ch) && i > 0 && isHigh(u[i - 1]))
            let surrogate = isHigh(ch) || isLow(ch)
            let format = !surrogate && Unicode.Scalar(ch).map { $0.properties.generalCategory == .format } == true
            let bad = ch < 0x20 || ch == 0x7F || reserved.contains(ch) || format || (surrogate && !paired)
            o.append(bad ? 0x20 : ch)
        }
        var c = DataText.replace(javaWs, String(decoding: o, as: UTF16.self), " ")
        c = DataChars.trim(c)
        var cu = Array(c.utf16)
        while let f = cu.first, f == 0x2E || f == 0x20 { cu.removeFirst() }
        func cut(_ t: [UInt16], _ n: Int) -> [UInt16] {
            if n >= 1 && n < t.count && isHigh(t[n - 1]) { return Array(t.prefix(n - 1)) }
            return Array(t.prefix(n))
        }
        func str(_ a: [UInt16]) -> String { String(decoding: a, as: UTF16.self) }
        let dot = cu.lastIndex(of: 0x2E) ?? -1
        let keep = cu.count > 80 && dot > 0 && cu.count - dot <= 6 ? cu.count - dot : 0
        if keep > 0 { return DataChars.trim(str(cut(cu, 80 - keep))) + str(Array(cu[dot...])) }
        return DataChars.trim(str(cut(cu, 80)))
    }
}

/// Executes the declared action types; every refusal is decided here (permission, privacy gate, content, destination).
/// Kotlin source: ExtensionActions.kt (`ActionRunner`).
public final class ActionRunner {
    private let env: ExtActionEnv
    public init(env: ExtActionEnv) { self.env = env }

    public func run(_ ext: ExtensionRegistry.Live, actionId: String, params: [String: String], gesture: ExtGestureContext) -> ActionResult {
        guard let spec = ext.manifest.action(actionId) else { return .refused(.UNKNOWN_ACTION) }
        let perms = Set(ext.manifest.permissions)
        let templates = templatesOf(spec)
        let used = Set(templates.flatMap { ExtTemplate.tokens($0) })
        let usesPrivate = used.contains { $0 == "typed" || $0 == "selection" || $0 == "clipboard" }

        for t in templates where !ExtTemplate.requiredPermissions(t).isSubset(of: perms) { return .refused(.NO_PERMISSION) }
        if case .copy = spec, !perms.contains(ExtPerm.CLIPBOARD) { return .refused(.NO_PERMISSION) }
        if case .saveToFolder = spec, !perms.contains(ExtPerm.FOLDER_WRITE) { return .refused(.NO_PERMISSION) }

        if usesPrivate && gesture.blocked { return .refused(.PRIVATE_FIELD) }

        let canRead = perms.contains(ExtPerm.TYPED_READ) && !gesture.blocked
        let typed = canRead ? gesture.typed ?? "" : ""
        let selection = canRead ? gesture.selection ?? "" : ""
        let clip = used.contains("clipboard") && perms.contains(ExtPerm.CLIPBOARD) ? env.clipboardText() ?? "" : ""
        func blank(_ s: String) -> Bool { DataChars.trim(s).isEmpty }
        if (used.contains("typed") || used.contains("selection")) && blank(typed) && blank(selection) { return .refused(.NOTHING_TYPED) }

        let now = env.nowMillis()
        let zone = env.timeZone
        func resolve(_ name: String) -> String? {
            switch name {
            case "typed": return DataText.take(typed, ExtTemplateEngine.MAX_TEXT)
            case "selection": return DataText.take(selection, ExtTemplateEngine.MAX_TEXT)
            case "clipboard": return DataText.take(clip, ExtTemplateEngine.MAX_TEXT)
            case "title": return params["title"] ?? ActionRunner.titleOf(!blank(typed) ? typed : !blank(selection) ? selection : clip, now: now, zone: zone)
            case "date": return ActionRunner.format("yyyy-MM-dd", now, zone)
            case "time": return ActionRunner.format("HH:mm", now, zone)
            case "datetime": return ActionRunner.format("yyyy-MM-dd HH:mm", now, zone)
            default:
                if name.hasPrefix("config.") {
                    let k = String(name.dropFirst(7))
                    let f = ext.manifest.field(k)
                    if f?.type == .folder { return "" }
                    if f?.template == true { return ext.config[k].map { optionTemplate($0, resolve) } }
                    return ext.config[k]
                }
                if name.hasPrefix("param.") { return params[String(name.dropFirst(6))] }
                return nil
            }
        }

        switch spec {
        case .openSettings: return done(env.openSettings(extId: ext.extId))
        case .insertText(_, _, _, let t):
            guard let s = text(t, resolve) else { return .refused(.TOO_LONG) }
            return done(env.insertText(s))
        case .copy(_, _, _, let t):
            guard let s = text(t, resolve) else { return .refused(.TOO_LONG) }
            return done(env.copy(s))
        case .share(_, _, _, let t, let subject):
            guard let body = text(t, resolve) else { return .refused(.TOO_LONG) }
            return done(env.share(body, subject: DataText.take(ExtTemplateEngine.expand(subject, .TEXT, resolve), 100)))
        case .openUri(_, _, _, let ut):
            let uri = ExtTemplateEngine.expand(ut, .URI, resolve)
            if DataText.len(uri) > ExtTemplateEngine.MAX_URI { return .refused(.TOO_LONG) }
            let scheme = uri.contains(":") ? String(uri[..<uri.firstIndex(of: ":")!]).lowercased() : ""
            if !ExtensionLimits.URI_SCHEMES.contains(scheme) || !perms.contains(ExtPerm.uri(scheme)) || uri.utf16.contains(where: { $0 <= 0x20 || $0 == 0x7F }) {
                return .refused(.BAD_URI)
            }
            return done(env.openUri(uri))
        case .saveToFolder(_, _, _, let folderKey, let fileName, let t, let append, let appendKey, let appendIn):
            guard let folder = ext.config[folderKey], !folder.isEmpty else { return .refused(.NO_FOLDER) }
            var name = ExtTemplateEngine.fileName(ExtTemplateEngine.expand(fileName, .FILENAME, resolve))
            if name.isEmpty { name = "note.md" }
            guard let body = text(t, resolve) else { return .refused(.TOO_LONG) }
            let app = append || (appendKey != nil && ext.config[appendKey!].map { appendIn.contains($0) } == true)
            return done(env.saveToFolder(folder, fileName: name, content: body, append: app))
        case .launchPage(_, _, _, let page): return done(env.launchPage(extId: ext.extId, page: page))
        }
    }

    private func done(_ ok: Bool) -> ActionResult { ok ? .done : .failed }
    private func text(_ template: String, _ resolve: (String) -> String?) -> String? {
        let s = ExtTemplateEngine.expand(template, .TEXT, resolve)
        return DataText.len(s) <= ExtTemplateEngine.MAX_TEXT ? s : nil
    }
    private func templatesOf(_ spec: ActionSpec) -> [String] {
        switch spec {
        case .insertText(_, _, _, let t), .copy(_, _, _, let t): return [t]
        case .share(_, _, _, let t, let s): return [t, s]
        case .openUri(_, _, _, let u): return [u]
        case .saveToFolder(_, _, _, _, let f, let t, _, _, _): return [t, f]
        case .launchPage, .openSettings: return []
        }
    }
    private func optionTemplate(_ value: String, _ outer: (String) -> String?) -> String {
        ExtTemplateEngine.expand(value, .TEXT) { n in ExtTemplate.RESTRICTED_VARS.contains(n) || n.hasPrefix("param.") ? outer(n) : nil }
    }

    static func format(_ pattern: String, _ ms: Int64, _ zone: TimeZone) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = zone; f.dateFormat = pattern
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
    }

    private static let heading = DataText.regex("^#+[ \\t\\n\\u000B\\f\\r]*")
    /// First non-blank line, shortened (the default `{{title}}`); with no text, "Note yyyy-MM-dd HH-mm".
    public static func titleOf(_ text: String, now: Int64, zone: TimeZone = .current) -> String {
        let lines = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n").components(separatedBy: "\n")
        let first = lines.map(DataChars.trim).first { !$0.isEmpty }.map { DataText.replace(heading, $0, "") } ?? ""
        if first.isEmpty { return "Note " + format("yyyy-MM-dd HH-mm", now, zone) }
        return DataText.len(first) <= 60 ? first : DataChars.trimEnd(DataText.take(first, 60))
    }
}

/// Writes a text file into a folder the user picked. On iOS the folder value is a `file://` URL or a `bookmark:`
/// security-scoped bookmark (base64); an Android `content://` tree URI (from an imported config) cannot be used.
/// Kotlin source: ExtensionActionEnv.kt (`ExtensionFolderWriter`).
public enum ExtensionFolderWriter {
    static let MAX_EXISTING = 5 * 1024 * 1024

    /// The folder a stored option value names, or nil when it cannot be used here.
    public static func resolve(_ value: String) -> URL? {
        if value.hasPrefix("file://") { return URL(string: value) }
        #if os(iOS) || os(macOS)
        if value.hasPrefix("bookmark:"), let d = Data(base64Encoded: String(value.dropFirst(9))) {
            var stale = false
            return try? URL(resolvingBookmarkData: d, options: [], relativeTo: nil, bookmarkDataIsStale: &stale)
        }
        #endif
        return nil
    }

    public static func write(folderValue: String, fileName: String, content: String, append: Bool) -> Bool {
        guard let dir = resolve(folderValue) else { return false }
        #if os(iOS) || os(macOS)
        let scoped = dir.startAccessingSecurityScopedResource()
        defer { if scoped { dir.stopAccessingSecurityScopedResource() } }
        #endif
        return write(dir: dir, fileName: fileName, content: content, append: append)
    }

    public static func write(dir: URL, fileName: String, content: String, append: Bool) -> Bool {
        guard DataFiles.isDir(dir) else { return false }
        let existing = Set(DataFiles.list(dir).map(\.lastPathComponent))
        let hit = existing.contains(fileName) ? dir.appendingPathComponent(fileName) : nil
        do {
            if append, let hit {
                if DataFiles.size(hit) > Int64(MAX_EXISTING) { return false }
                let old = [UInt8]((try? Data(contentsOf: hit)) ?? Data())
                try Data(appended(old, content)).write(to: hit)
                return true
            }
            let target = hit == nil ? fileName : uniqueName(fileName, existing)
            let url = dir.appendingPathComponent(target)
            try Data(content.utf8).write(to: url, options: .withoutOverwriting)
            return true
        } catch { return false }
    }

    /// The bytes after an append: a blank line separates new text ("\n" when the file already ends a line).
    public static func appended(_ old: [UInt8], _ content: String) -> [UInt8] {
        let sep = !old.isEmpty && old.last != 0x0A ? "\n\n" : !old.isEmpty ? "\n" : ""
        return old + Array((sep + content).utf8)
    }

    public static func uniqueName(_ name: String, _ taken: Set<String>, now: Int64 = DataClock.nowMs()) -> String {
        if !taken.contains(name) { return name }
        let u = Array(name.utf16)
        let d = u.lastIndex(of: 0x2E).flatMap { $0 > 0 ? $0 : nil } ?? u.count
        let base = String(decoding: u[..<d], as: UTF16.self), ext = String(decoding: u[d...], as: UTF16.self)
        for i in 2...999 { let n = "\(base) (\(i))\(ext)"; if !taken.contains(n) { return n } }
        return "\(base) (\(now))\(ext)"
    }
}
