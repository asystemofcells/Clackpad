import QtQuick 2.9
import Clackpad 1.0

// One drawn key. It takes no input itself: KeyboardView tracks every finger on the whole board, which is
// what lets two thumbs overlap and a glide cross keys.
Item {
    id: key

    property var look
    property real unit: 1          // pixels per design unit
    property string kind: "char"
    property string label: ""
    property string hint: ""
    property bool fromRight: false  // lit from the right
    property bool held: false
    property bool on: false        // shift armed
    property bool locked: false    // caps lock
    readonly property color ink: on || locked || held ? look.accent : kind === "char" ? look.legend : look.mark
    readonly property real sink: held ? 3 * unit : 0

    BoardArt {
        id: cap
        look: key.look.id
        unit: key.unit
        bleed: 16 * key.unit
        x: 4 * key.unit - bleed
        y: 4 * key.unit - bleed
        width: key.width - 8 * key.unit + 2 * bleed
        height: key.height - 11 * key.unit + 2 * bleed
        space: key.kind === "space"
        fromRight: key.fromRight
        held: key.held
    }

    Item {
        id: face
        y: 4 * key.unit + key.sink
        width: parent.width
        height: parent.height - 11 * key.unit

        Text {
            anchors.centerIn: parent
            visible: text !== ""
            text: key.label
            color: key.ink
            font.pixelSize: Math.max(1, Math.round(Math.min(face.height * 0.48, face.width * (key.label.length > 1 ? 0.27 : 0.56))))
        }

        Text {
            anchors { top: parent.top; right: parent.right; topMargin: Math.round(face.height * (0.06 + key.look.round)); rightMargin: Math.round(9 * key.unit + face.width * (0.06 + 2 * key.look.round)) }
            visible: key.hint !== ""
            text: key.hint
            color: key.look.hint
            font.pixelSize: Math.max(1, Math.round(face.height * 0.2))
        }

        LineIcon {
            anchors.centerIn: parent
            width: Math.round(Math.min(face.width * 0.5, face.height * 0.52))
            height: width
            visible: name !== ""
            color: key.ink
            name: key.kind === "shift" ? (key.locked ? "shift-lock" : key.on ? "shift-on" : "shift") : key.kind === "back" || key.kind === "enter" ? key.kind : ""
        }
    }
}
