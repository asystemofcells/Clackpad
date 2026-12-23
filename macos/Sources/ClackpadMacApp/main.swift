import Foundation
import ClackpadMacUI

// `Clackpad --turn-on` does what the window's Turn on button does, for scripts; `--remove` undoes it.
if CommandLine.arguments.contains("--turn-on") {
    Shared.start()
    do { try InputMethod.install() } catch { print("install failed: \(error)"); exit(1) }
    InputMethod.add()
    InputMethod.selectWhenAllowed(within: 90) { inUse in
        print("\(InputMethod.state)\n\(InputMethod.report)")
        exit(inUse ? 0 : 2)
    }
    RunLoop.main.run()
}
if CommandLine.arguments.contains("--remove") {
    Shared.start()
    do { try InputMethod.remove() } catch { print("remove failed: \(error)"); exit(1) }
    print(InputMethod.state)
    exit(0)
}
ClackpadApp.main()
