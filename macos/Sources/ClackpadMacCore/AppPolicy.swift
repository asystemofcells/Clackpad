import Foundation

/// How much Clackpad does in one app.
public enum AppMode: String, CaseIterable, Codable {
    /// Correct, suggest and learn.
    case full
    /// The strip only: nothing you type is changed, and nothing is learned.
    case words
    /// Every key goes straight through. The tools panel still opens.
    case off

    public var label: String {
        switch self { case .full: return "On"; case .words: return "Words only"; case .off: return "Off" }
    }
}

/// Which apps are left alone unless the person says otherwise.
public enum AppPolicy {
    static let offPrefixes = [
        // terminals
        "com.apple.Terminal", "com.googlecode.iterm2", "dev.warp.", "net.kovidgoyal.kitty", "org.alacritty", "io.alacritty",
        "com.github.wez.wezterm", "com.mitchellh.ghostty", "co.zeit.hyper", "org.tabby", "com.termius",
        // code editors
        "com.apple.dt.", "com.microsoft.VSCode", "com.visualstudio.code", "com.vscodium", "com.todesktop.230313mzl4w4u92",
        "com.exafunction.windsurf", "dev.zed.", "com.sublimetext.", "com.jetbrains.", "com.google.android.studio", "com.panic.Nova",
        "com.barebones.bbedit", "com.macromates.", "org.vim.", "com.neovide.", "org.gnu.Emacs", "com.coteditor.",
        "com.apple.ScriptEditor2", "com.apple.Automator", "com.tinyapp.TablePlus", "com.postmanlabs.", "org.godotengine.", "com.unity3d.",
        // other computers' keyboards
        "com.apple.ScreenSharing", "com.microsoft.rdc.", "com.parallels.", "com.vmware.fusion", "com.utmapp.", "org.virtualbox.", "com.teamviewer.",
        "com.carriez.rustdesk", "com.philandro.anydesk",
        // passwords, launchers and file names
        "com.apple.Passwords", "com.apple.keychainaccess", "com.1password.", "com.agilebits.", "com.bitwarden.", "org.keepassxc.", "com.dashlane.",
        "com.apple.Spotlight", "com.raycast.", "com.runningwithcrayons.", "com.apple.finder", "com.apple.systempreferences", "com.apple.loginwindow",
        "com.apple.SecurityAgent",
    ]

    /// Address and search bars live here, so the first word of an empty field is not capitalised.
    static let browserPrefixes = [
        "com.apple.Safari", "com.google.Chrome", "org.chromium.", "org.mozilla.", "com.microsoft.edgemac", "com.brave.", "company.thebrowser.",
        "com.operasoftware.", "com.vivaldi.", "app.zen-browser.", "com.kagi.", "com.duckduckgo.",
    ]

    public static func defaultMode(_ bundleID: String) -> AppMode {
        if bundleID.isEmpty { return .words }
        let id = bundleID.lowercased()
        return offPrefixes.contains { id.hasPrefix($0.lowercased()) } ? .off : .full
    }

    public static func capitalisesEmptyField(_ bundleID: String) -> Bool {
        let id = bundleID.lowercased()
        return !browserPrefixes.contains { id.hasPrefix($0.lowercased()) }
    }
}
