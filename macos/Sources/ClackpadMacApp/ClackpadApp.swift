import AppKit
import SwiftUI
import ClackpadMacUI

/// The app people open: turns the input method on, and holds the settings.
struct ClackpadApp: App {
    @NSApplicationDelegateAdaptor private var delegate: Delegate

    var body: some Scene {
        Window("Clackpad", id: "settings") {
            SettingsView(store: delegate.store).onAppear { delegate.store.follow() }
        }
        .windowStyle(.hiddenTitleBar)
        .windowResizability(.contentMinSize)
        .defaultSize(width: SettingsView.size.width, height: SettingsView.size.height)
        .commands { CommandGroup(replacing: .newItem) {} }
    }
}

final class Delegate: NSObject, NSApplicationDelegate {
    lazy var store = SettingsStore()
    override init() {
        Shared.start()
        super.init()
        // The input method adds words and settings of its own while this window is open.
        Shared.onChange { [weak self] _ in self?.store.openRequestedPage(); self?.store.changed() }
    }
    func applicationDidBecomeActive(_ n: Notification) { store.openRequestedPage(); store.refresh(); store.changed() }
    func applicationShouldTerminateAfterLastWindowClosed(_ a: NSApplication) -> Bool { true }
}
