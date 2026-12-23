import AppKit
import InputMethodKit
import ClackpadMacUI

// The input method process. macOS starts it when Clackpad is chosen as the input source and talks to it
// over the connection named in Info.plist; there is no window and no Dock icon.
Shared.start()
let app = NSApplication.shared
app.setActivationPolicy(.accessory)
InputRuntime.start()
let connection = Bundle.main.object(forInfoDictionaryKey: "InputMethodConnectionName") as? String
guard let server = IMKServer(name: connection, bundleIdentifier: Bundle.main.bundleIdentifier) else { exit(1) }
withExtendedLifetime(server) { app.run() }
