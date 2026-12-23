import QtQuick 2.9
import Clackpad 1.0

// The snippets. On the board a tap types one; in the app's settings a tap opens it.
ListView {
    id: list

    property var look
    property real unit: 18
    property string emptyText: "No snippets yet"
    signal picked(string key, string text)

    clip: true
    model: clackpadUser.snippets
    boundsBehavior: Flickable.StopAtBounds

    delegate: Item {
        objectName: "snippet_" + modelData.key
        width: list.width
        height: Math.round(list.unit * 2.7)
        opacity: area.pressed ? 0.6 : 1
        Text {
            id: key
            anchors.verticalCenter: parent.verticalCenter
            width: Math.min(implicitWidth, list.width * 0.35)
            elide: Text.ElideRight
            text: modelData.key
            color: list.look.accent
            font.pixelSize: Math.round(list.unit * 0.95)
        }
        Text {
            anchors { left: key.right; leftMargin: list.unit; right: parent.right; verticalCenter: parent.verticalCenter }
            elide: Text.ElideRight
            text: modelData.text
            color: list.look.ink
            font.pixelSize: Math.round(list.unit * 0.95)
        }
        MouseArea { id: area; anchors.fill: parent; onClicked: list.picked(modelData.key, modelData.text) }
    }

    Text {
        anchors.centerIn: parent
        visible: list.count === 0
        text: list.emptyText
        color: list.look.dim
        font.pixelSize: Math.round(list.unit * 0.95)
    }
}
