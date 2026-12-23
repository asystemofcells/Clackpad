import Carbon.HIToolbox
import Foundation
func prop(_ s: TISInputSource, _ k: CFString) -> AnyObject? { TISGetInputSourceProperty(s, k).map { Unmanaged<AnyObject>.fromOpaque($0).takeUnretainedValue() } }
let all = TISCreateInputSourceList(nil, true).takeRetainedValue() as! [TISInputSource]
func find(_ id: String) -> TISInputSource? { all.first { prop($0, kTISPropertyInputSourceID) as? String == id } }
let a = CommandLine.arguments
switch a[1] {
case "list":
    print("sources known: \(all.count)")
    for s in all where (prop(s, kTISPropertyInputSourceID) as? String ?? "").contains(a[2]) {
        print("  \(prop(s, kTISPropertyInputSourceID)!) type \(prop(s, kTISPropertyInputSourceType)!) enableCapable \(prop(s, kTISPropertyInputSourceIsEnableCapable)!) enabled \(prop(s, kTISPropertyInputSourceIsEnabled)!) selectable \(prop(s, kTISPropertyInputSourceIsSelectCapable)!) selected \(prop(s, kTISPropertyInputSourceIsSelected)!)")
    }
case "enable": print("enable", find(a[2]).map { TISEnableInputSource($0) } ?? -1)
case "select": print("select", find(a[2]).map { TISSelectInputSource($0) } ?? -1)
case "register": print("register", TISRegisterInputSource(URL(fileURLWithPath: a[2]) as CFURL))
case "click":
    let at = CGPoint(x: Double(a[2])!, y: Double(a[3])!)
    for t in [CGEventType.mouseMoved, .leftMouseDown, .leftMouseUp] {
        CGEvent(mouseEventSource: nil, mouseType: t, mouseCursorPosition: at, mouseButton: .left)?.post(tap: .cghidEventTap); usleep(120_000)
    }
    print("clicked", at)
default: print("current", prop(TISCopyCurrentKeyboardInputSource().takeRetainedValue(), kTISPropertyInputSourceID)!)
}
