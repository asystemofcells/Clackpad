import AppKit
import Carbon.HIToolbox
import WebKit

// A plain Cocoa app with real text fields, for scripts/e2e.sh. It knows nothing about Clackpad.
// Reads commands from the file named by the first argument (one line, replaced each time) and writes
// what its fields hold to the second.
let commands = URL(fileURLWithPath: CommandLine.arguments[1]), output = URL(fileURLWithPath: CommandLine.arguments[2])

final class Host: NSObject, NSApplicationDelegate {
    let window = NSWindow(contentRect: CGRect(x: 200, y: 260, width: 640, height: 420), styleMask: [.titled], backing: .buffered, defer: false)
    let text = NSTextView(frame: CGRect(x: 0, y: 0, width: 600, height: 150))
    let secret = NSSecureTextField(frame: CGRect(x: 20, y: 200, width: 600, height: 24))
    let web = WKWebView(frame: CGRect(x: 20, y: 20, width: 600, height: 160))
    var last = ""
    var webValue = ""
    var webBusy = false
    var picked: OSStatus = 1

    func applicationDidFinishLaunching(_ n: Notification) {
        let scroll = NSScrollView(frame: CGRect(x: 20, y: 240, width: 600, height: 160))
        text.isRichText = false
        text.font = .systemFont(ofSize: 16)
        text.allowsUndo = true
        // Only Clackpad may change what is typed here.
        text.isAutomaticSpellingCorrectionEnabled = false
        text.isAutomaticTextReplacementEnabled = false
        text.isAutomaticQuoteSubstitutionEnabled = false
        text.isAutomaticDashSubstitutionEnabled = false
        text.isContinuousSpellCheckingEnabled = false
        if #available(macOS 14, *) { text.inlinePredictionType = .no }
        text.autoresizingMask = [.width]
        scroll.documentView = text
        window.title = "Letters"
        window.contentView?.addSubview(scroll)
        window.contentView?.addSubview(secret)
        window.contentView?.addSubview(web)
        web.loadHTMLString("<body style='margin:0'><textarea id=t autocorrect=off autocapitalize=off spellcheck=false style='width:100%;height:140px;font:16px system-ui'></textarea>", baseURL: nil)
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(text)
        NSApp.activate(ignoringOtherApps: true)
        Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in self?.tick() }
    }

    func tick() {
        if let c = try? String(contentsOf: commands, encoding: .utf8), c != last {
            last = c
            run(c.split(separator: " ", maxSplits: 2).map(String.init))
        }
        if !webBusy {
            webBusy = true
            web.evaluateJavaScript("document.getElementById('t').value") { [weak self] v, _ in self?.webValue = v as? String ?? ""; self?.webBusy = false }
        }
        var id = ""
        if let source = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(), let p = TISGetInputSourceProperty(source, kTISPropertyInputSourceID) {
            id = Unmanaged<CFString>.fromOpaque(p).takeUnretainedValue() as String
        }
        let state: [String: Any] = ["text": text.string, "caret": text.selectedRange().location, "secret": secret.stringValue, "web": webValue,
                                    "source": id, "active": NSApp.isActive, "secure": IsSecureEventInputEnabled(), "done": last, "picked": Int(picked)]
        if let d = try? JSONSerialization.data(withJSONObject: state) { try? d.write(to: output, options: .atomic) }
    }

    /// "<n> text|secret|web|clear|source ID"
    func run(_ c: [String]) {
        guard c.count > 1 else { return }
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
        switch c[1].trimmingCharacters(in: .whitespacesAndNewlines) {
        case "text": window.makeFirstResponder(text)
        case "secret": window.makeFirstResponder(secret)
        case "web":
            window.makeFirstResponder(web)
            web.evaluateJavaScript("document.getElementById('t').focus()", completionHandler: nil)
        case "clear":
            text.string = ""
            secret.stringValue = ""
            web.evaluateJavaScript("document.getElementById('t').value=''", completionHandler: nil)
        case "source":
            // What picking it in the menu bar's input menu does: the front app asks for the source.
            let filter = [kTISPropertyInputSourceID as String: c[2].trimmingCharacters(in: .whitespacesAndNewlines)] as CFDictionary
            if let s = (TISCreateInputSourceList(filter, false)?.takeRetainedValue() as? [TISInputSource])?.first { picked = TISSelectInputSource(s) }
        default: break
        }
    }
}

let app = NSApplication.shared
app.setActivationPolicy(.regular)
let host = Host()
// The usual Edit commands, so Command-A and Command-Z do what they do in any app.
let edit = NSMenu(title: "Edit")
edit.addItem(withTitle: "Undo", action: Selector(("undo:")), keyEquivalent: "z")
edit.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
let bar = NSMenu()
for m in [NSMenu(title: "Letters"), edit] { let i = NSMenuItem(); i.submenu = m; bar.addItem(i) }
app.mainMenu = bar
app.delegate = host
app.run()
