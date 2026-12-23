import Foundation
import ClackpadMacUI

// `Clackpad --turn-on` does what the window's Turn on button does, for scripts; `--remove` undoes it.
if CommandLine.arguments.contains("--turn-on") {
    Shared.start()
    do { try InputMethod.install() } catch { print("install failed: \(error)"); exit(1) }
    InputMethod.add()
    InputMethod.select()
    // macOS answers a moment later.
    RunLoop.current.run(until: Date().addingTimeInterval(2))
    print(InputMethod.state)
    exit(InputMethod.state == .inUse ? 0 : 2)
}
if CommandLine.arguments.contains("--remove") {
    Shared.start()
    do { try InputMethod.remove() } catch { print("remove failed: \(error)"); exit(1) }
    print(InputMethod.state)
    exit(0)
}
ClackpadApp.main()
