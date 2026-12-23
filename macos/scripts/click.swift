// Clicks the mouse at a point on the screen: click X Y. For e2e.sh on CI.
import CoreGraphics
import Foundation

let at = CGPoint(x: Double(CommandLine.arguments[1])!, y: Double(CommandLine.arguments[2])!)
for t in [CGEventType.mouseMoved, .leftMouseDown, .leftMouseUp] {
    CGEvent(mouseEventSource: nil, mouseType: t, mouseCursorPosition: at, mouseButton: .left)?.post(tap: .cghidEventTap)
    usleep(120_000)
}
print("clicked \(at)")
