import AppKit
import SwiftUI
import XCTest
import ClackpadCore
import ClackpadMacCore
@testable import ClackpadMacUI

/// Draws the strip, the tools panel and every settings page, light and dark, into CLACKPAD_PICTURES
/// (build/pictures by default), and checks that each one drew something.
final class PictureTests: XCTestCase {
    private var folder: URL {
        URL(fileURLWithPath: ProcessInfo.processInfo.environment["CLACKPAD_PICTURES"] ?? FileManager.default.currentDirectoryPath + "/build/pictures")
    }

    private func draw(_ view: NSView, _ name: String, dark: Bool, padding: CGFloat = 0, wait: TimeInterval = 0.2) throws {
        let size = CGSize(width: view.frame.width + 2 * padding, height: view.frame.height + 2 * padding)
        let w = NSWindow(contentRect: CGRect(origin: CGPoint(x: -4000, y: 0), size: size), styleMask: .borderless, backing: .buffered, defer: false)
        w.isReleasedWhenClosed = false
        w.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
        w.backgroundColor = dark ? NSColor(white: 0.16, alpha: 1) : .white
        let back = NSView(frame: CGRect(origin: .zero, size: size))
        back.wantsLayer = true
        back.layer?.backgroundColor = w.backgroundColor.cgColor
        w.contentView = back
        view.setFrameOrigin(CGPoint(x: padding, y: padding))
        back.addSubview(view)
        w.orderFrontRegardless()
        RunLoop.current.run(until: Date().addingTimeInterval(wait))
        back.layoutSubtreeIfNeeded()
        let rep = try XCTUnwrap(back.bitmapImageRepForCachingDisplay(in: back.bounds))
        back.cacheDisplay(in: back.bounds, to: rep)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let png = try XCTUnwrap(rep.representation(using: .png, properties: [:]))
        try png.write(to: folder.appendingPathComponent("\(name)-\(dark ? "dark" : "light").png"))
        XCTAssertGreaterThan(png.count, 1500, name)
        w.orderOut(nil)
    }

    func testStrip() throws {
        _ = World.runtime
        for dark in [true, false] {
            let all = NSView(frame: CGRect(x: 0, y: 0, width: 420, height: 160))
            var y: CGFloat = 118
            for c in [StripContent.words(["tomorrow", "tomorrow's", "tomorrows"]), .fixed(from: "teh", to: "the"), .words(["you", "a", "the"])] {
                let v = StripView()
                v.appearance = NSAppearance(named: dark ? .darkAqua : .aqua)
                v.set(c)
                v.setFrameOrigin(CGPoint(x: 0, y: y))
                all.addSubview(v)
                y -= 56
            }
            try draw(all, "strip", dark: dark, padding: 24)
        }
    }

    func testTools() throws {
        let r = World.runtime
        let s = r.settings
        s.keepsClipboard = true
        ClipStore.shared.clear()
        for t in ["Meet at the north gate at 7", "https://asystemofcells.com/clackpad", "4111 1111 1111 1111", "Thanks, that works for me. See you then."] { ClipStore.shared.record(text: t) }
        ClipStore.shared.pin(id: ClipStore.shared.list().last!.id, pinned: true)
        s.saveSnippet(key: "/addr", text: "12 Lake Road, Hyderabad"); s.saveSnippet(key: "/today", text: "{date}")
        for e in ["🙏", "🚀", "😂"] { EmojiCatalog.recordRecent(s.prefs, e, isPrivate: false) }
        for dark in [true, false] {
            for tab in PanelTab.allCases {
                r.tools.canRewrite = { true }
                let state = r.tools.makeState(selection: tab == .transform || tab == .rewrite ? "the quick brown fox" : nil)
                state.model.open(tab)
                if tab == .rewrite { state.rewrite = .done("A quick brown fox went by, and nobody in the yard looked up.") }
                let h = NSHostingView(rootView: ToolsPanelView(state: state))
                h.frame = CGRect(origin: .zero, size: ToolsPanelView.size)
                try draw(h, "tools-\(tab.rawValue)", dark: dark, padding: 24)
            }
        }
        r.tools.canRewrite = { false }
        s.keepsClipboard = false
        ClipStore.shared.clear()
        s.snippets = []
    }

    func testSettings() throws {
        let s = World.runtime.settings
        s.saveSnippet(key: "/addr", text: "12 Lake Road, Hyderabad"); s.saveSnippet(key: "/sig", text: "Warmly, M.")
        _ = UserCorrections.addNever(s.prefs, "teh"); _ = UserCorrections.addNever(s.prefs, "wrld")
        VernacularStore.save(.vernacular(), OrderedJSONObject.parseOrEmpty("{\"en\":{\"clackpad\":9,\"fonebrew\":6,\"hyle\":4,\"liftoff\":3}}"))
        UserCorrections.save(.corrections(), OrderedRules([("adress", "address")]))
        let ids = ["com.apple.Notes", "com.apple.mail", "com.apple.Safari", "com.apple.Terminal", "com.apple.TextEdit"]
        for dark in [true, false] {
            func page(_ p: SettingsPage, _ state: InputMethod.State, _ name: String) throws {
                let store = SettingsStore(settings: s, stateSource: { state }, apps: { ids.map(SettingsStore.row) })
                store.systemCorrects = { true }
                store.page = p
                let h = NSHostingView(rootView: SettingsView(store: store))
                h.frame = CGRect(origin: .zero, size: SettingsView.size)
                try draw(h, name, dark: dark, wait: 0.35)
            }
            try page(.setup, .missing, "settings-first-run")
            try page(.setup, .installed, "settings-add")
            for p in SettingsPage.allCases { try page(p, .inUse, "settings-\(p.rawValue)") }
        }
        UserCorrections.save(.corrections(), OrderedRules())
        VernacularStore.forgetAll()
        s.prefs.remove("no_correct")
        s.snippets = []
        World.runtime.engine.reloadLearnedWords()
        World.runtime.engine.reloadSettings()
    }
}
