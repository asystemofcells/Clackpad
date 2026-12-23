import QtQuick 2.9
import Clackpad 1.0

// A page over the writing page: a way back, a title and perhaps one thing to do.
Rectangle {
    id: sheet

    property var look
    property real unit: 18
    property string title: ""
    property string action: ""       // an icon
    property string actionLabel: ""
    default property alias content: body.data
    signal back()
    signal act()

    color: look.page
    MouseArea { anchors.fill: parent } // nothing goes through to what is underneath

    IconButton {
        id: backButton
        objectName: "sheetBack"
        anchors { left: parent.left; leftMargin: sheet.unit * 0.4; top: parent.top; topMargin: sheet.unit * 0.5 }
        width: sheet.unit * 2.6
        height: width
        size: sheet.unit * 1.3
        name: "left"
        label: "Back"
        color: sheet.look.ink
        onClicked: sheet.back()
    }
    Text {
        anchors { left: backButton.right; leftMargin: sheet.unit * 0.2; verticalCenter: backButton.verticalCenter }
        text: sheet.title
        color: sheet.look.ink
        font { pixelSize: Math.round(sheet.unit * 1.15); bold: true }
    }
    IconButton {
        objectName: "sheetAction"
        anchors { right: parent.right; rightMargin: sheet.unit * 0.6; verticalCenter: backButton.verticalCenter }
        width: sheet.unit * 2.6
        height: width
        size: sheet.unit * 1.3
        visible: sheet.action !== ""
        name: sheet.action
        label: sheet.actionLabel
        color: sheet.look.accent
        onClicked: sheet.act()
    }

    Item {
        id: body
        anchors {
            left: parent.left; right: parent.right; top: backButton.bottom; bottom: parent.bottom
            leftMargin: Math.max(sheet.unit * 1.2, (sheet.width - sheet.unit * 34) / 2); rightMargin: anchors.leftMargin; topMargin: sheet.unit * 0.6
        }
    }
}
