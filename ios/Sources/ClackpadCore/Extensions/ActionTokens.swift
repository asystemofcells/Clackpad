import Foundation

/// The template variables an action's templates use, so the keyboard asks the host to read field text (and the
/// pasteboard) only when the tapped action needs it. Kotlin source: ExtensionToolsTab.kt (`ActionRunnerUse`).
public enum ActionRunnerUse {
    public static func tokens(_ spec: ActionSpec) -> Set<String> {
        let templates: [String]
        switch spec {
        case .insertText(_, _, _, let t), .copy(_, _, _, let t): templates = [t]
        case .share(_, _, _, let t, let s): templates = [t, s]
        case .openUri(_, _, _, let u): templates = [u]
        case .saveToFolder(_, _, _, _, let f, let t, _, _, _): templates = [t, f]
        case .launchPage, .openSettings: templates = []
        }
        return Set(templates.flatMap { ExtTemplate.tokens($0) })
    }

    /// True when the action reads the field (`typed`, `selection`, or the `title` derived from them).
    public static func readsField(_ spec: ActionSpec) -> Bool {
        let t = tokens(spec)
        return t.contains("typed") || t.contains("selection") || t.contains("title")
    }

    /// True when the action needs the system pasteboard: it reads `{{clipboard}}`, or its effect is a copy or a share
    /// (a keyboard cannot present a share sheet, so a share becomes a copy).
    public static func needsPasteboard(_ spec: ActionSpec) -> Bool {
        switch spec {
        case .copy, .share: return true
        default: return tokens(spec).contains("clipboard")
        }
    }
}
