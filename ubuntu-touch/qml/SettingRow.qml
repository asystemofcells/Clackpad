import QtQuick 2.9
import Clackpad 1.0

// One line of the settings: a name, perhaps a short note, and a switch or a way to go further.
Item {
    id: row

    property var look
    property real unit: 18
    property string label: ""
    property string note: ""
    property string value: ""
    property bool opens: false     // leads to another page
    property bool on: false        // the switch, for a row that does not open
    signal clicked()

    width: parent ? parent.width : 0
    height: Math.round(unit * (note !== "" ? 3.5 : 2.9))
    opacity: area.pressed ? 0.6 : 1
    Accessible.role: opens ? Accessible.Button : Accessible.CheckBox
    Accessible.name: label
    Accessible.checked: on

    Column {
        anchors { left: parent.left; right: end.left; rightMargin: row.unit; verticalCenter: parent.verticalCenter }
        spacing: row.unit * 0.15
        Text { width: parent.width; elide: Text.ElideRight; text: row.label; color: row.look.ink; font.pixelSize: Math.round(row.unit * 0.95) }
        Text { width: parent.width; elide: Text.ElideRight; visible: row.note !== ""; text: row.note; color: row.look.dim; font.pixelSize: Math.round(row.unit * 0.72) }
    }

    Item {
        id: end
        anchors { right: parent.right; verticalCenter: parent.verticalCenter }
        width: row.opens ? further.width + row.unit * 1.4 : row.unit * 2.4
        height: row.unit * 1.4

        Text {
            id: further
            anchors { right: chevron.left; verticalCenter: parent.verticalCenter }
            visible: row.opens
            text: row.value
            color: row.look.dim
            font.pixelSize: Math.round(row.unit * 0.85)
        }
        LineIcon {
            id: chevron
            anchors { right: parent.right; rightMargin: -row.unit * 0.3; verticalCenter: parent.verticalCenter }
            width: Math.round(row.unit * 1.2)
            height: width
            visible: row.opens
            name: "next"
            color: row.look.dim
        }
        Rectangle {
            anchors.fill: parent
            visible: !row.opens
            radius: height / 2
            color: row.on ? row.look.accent : row.look.off
            Behavior on color { ColorAnimation { duration: 120 } }
            Rectangle {
                readonly property real gap: row.unit * 0.16
                width: parent.height - 2 * gap
                height: width
                radius: width / 2
                y: gap
                x: row.on ? parent.width - width - gap : gap
                color: row.look.dark && row.on ? row.look.page : "#ffffff"
                Behavior on x { NumberAnimation { duration: 120 } }
            }
        }
    }

    MouseArea { id: area; anchors.fill: parent; onClicked: row.clicked() }
}
