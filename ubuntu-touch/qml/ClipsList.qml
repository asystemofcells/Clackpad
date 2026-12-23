import QtQuick 2.9
import Clackpad 1.0

// The clipboard history: a tap types a text again. What looks like a card number, a code or a token stays
// hidden until it is tapped once.
ListView {
    id: list

    property var look
    property real unit: 18
    property string shown: ""      // the hidden text that was tapped open
    signal picked(string text)

    clip: true
    model: clackpadUser.keepClips ? clackpadUser.clips : []
    boundsBehavior: Flickable.StopAtBounds

    /// The list is made anew after every change; it should not jump back to its top.
    function change(edit) {
        var y = contentY;
        edit();
        forceLayout();
        contentY = Math.max(0, Math.min(y, contentHeight - height));
    }

    delegate: Item {
        readonly property bool masked: modelData.sensitive && list.shown !== modelData.text
        objectName: "clip_" + index
        width: list.width
        height: Math.round(list.unit * 2.7)
        opacity: area.pressed ? 0.6 : 1
        Text {
            anchors { left: parent.left; right: pin.left; rightMargin: list.unit * 0.5; verticalCenter: parent.verticalCenter }
            elide: Text.ElideRight
            maximumLineCount: 1
            text: parent.masked ? "••••••••" : modelData.text.replace(/\s+/g, " ")
            textFormat: Text.PlainText
            color: list.look.ink
            font.pixelSize: Math.round(list.unit * 0.95)
        }
        MouseArea {
            id: area
            anchors.fill: parent
            onClicked: { if (parent.masked) list.shown = modelData.text; else list.picked(modelData.text); }
        }
        IconButton {
            id: pin
            objectName: "pin_" + index
            anchors.right: remove.left
            width: list.unit * 2.1
            height: parent.height
            size: list.unit * 1.1
            name: modelData.pinned ? "pinned" : "pin"
            label: modelData.pinned ? "Unpin" : "Keep"
            color: modelData.pinned ? list.look.accent : list.look.dim
            onClicked: { var text = modelData.text, pinned = modelData.pinned; list.change(function () { clackpadUser.pinClip(text, !pinned); }); }
        }
        IconButton {
            id: remove
            objectName: "removeClip_" + index
            anchors { right: parent.right; rightMargin: -list.unit * 0.5 }
            width: list.unit * 2.1
            height: parent.height
            size: list.unit
            name: "close"
            label: "Remove"
            color: list.look.dim
            onClicked: { var text = modelData.text; list.change(function () { clackpadUser.removeClip(text); }); }
        }
    }

    Text {
        anchors.centerIn: parent
        visible: clackpadUser.keepClips && list.count === 0
        text: "Nothing copied yet"
        color: list.look.dim
        font.pixelSize: Math.round(list.unit * 0.95)
    }
    SettingRow {
        objectName: "switchClipsOn"
        anchors { left: parent.left; right: parent.right; verticalCenter: parent.verticalCenter }
        visible: !clackpadUser.keepClips
        look: list.look
        unit: list.unit
        label: "Clipboard history"
        on: false
        onClicked: clackpadUser.keepClips = true
    }
}
