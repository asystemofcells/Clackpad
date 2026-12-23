import QtQuick 2.9
import Clackpad 1.0

// A line icon that can be tapped. `label` is what a screen reader says.
Item {
    id: button

    property alias name: icon.name
    property color color: "white"
    property string label: ""
    property real size: height * 0.5
    signal clicked()

    opacity: enabled ? (area.pressed ? 0.5 : 1) : 0.3
    Accessible.role: Accessible.Button
    Accessible.name: label

    LineIcon {
        id: icon
        anchors.centerIn: parent
        width: Math.round(button.size)
        height: width
        color: button.color
    }
    MouseArea { id: area; anchors.fill: parent; onClicked: button.clicked() }
}
