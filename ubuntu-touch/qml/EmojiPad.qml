import QtQuick 2.9
import "core/Emoji.js" as Emoji

// The emoji pad: a page per group along the bottom, the recently used first.
Item {
    id: pad

    property var look
    property real unit: 18
    readonly property string font: "Noto Color Emoji" // what Ubuntu Touch ships; other fonts draw some of them in black
    property int group: clackpadUser.recentEmoji.length > 0 ? 0 : 1
    property var recent: []        // as they were when the pad opened, so that they do not move under the finger
    signal picked(string emoji)

    Component.onCompleted: recent = clackpadUser.recentEmoji

    GridView {
        id: grid
        objectName: "emoji"
        anchors { left: parent.left; right: parent.right; top: parent.top; bottom: groups.top }
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        readonly property int columns: Math.max(5, Math.floor(width / (pad.unit * 2.5)))
        cellWidth: Math.floor(width / columns)
        cellHeight: Math.round(pad.unit * 2.4)
        model: pad.group === 0 ? pad.recent : Emoji.PAGES[pad.group - 1].emoji
        delegate: Item {
            objectName: "emoji_" + index
            width: grid.cellWidth
            height: grid.cellHeight
            Text { anchors.centerIn: parent; text: modelData; color: pad.look.ink; font { family: pad.font; pixelSize: Math.round(pad.unit * (area.pressed ? 1.8 : 1.45)) } }
            MouseArea { id: area; anchors.fill: parent; onClicked: pad.picked(modelData) }
        }
        Text {
            anchors.centerIn: parent
            visible: grid.count === 0
            text: "None used yet"
            color: pad.look.dim
            font.pixelSize: Math.round(pad.unit * 0.95)
        }
    }

    Row {
        id: groups
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom; bottomMargin: Math.round(pad.unit * 0.3) }
        height: Math.round(pad.unit * 2.1)
        Repeater {
            model: [Emoji.RECENT].concat(Emoji.PAGES.map(function (p) { return p.icon; }))
            delegate: Item {
                objectName: "group_" + index
                width: groups.width / (Emoji.PAGES.length + 1)
                height: groups.height
                Accessible.role: Accessible.Button
                Accessible.name: index === 0 ? "recently used" : Emoji.PAGES[index - 1].name
                Text { anchors.centerIn: parent; text: modelData; color: pad.look.ink; opacity: pad.group === index ? 1 : 0.45; font { family: pad.font; pixelSize: Math.round(pad.unit * 0.95) } }
                Rectangle {
                    anchors { bottom: parent.bottom; horizontalCenter: parent.horizontalCenter }
                    width: pad.unit
                    height: Math.max(2, pad.unit * 0.12)
                    radius: height / 2
                    color: pad.look.accent
                    visible: pad.group === index
                }
                MouseArea { anchors.fill: parent; onClicked: { pad.group = index; grid.positionViewAtBeginning(); } }
            }
        }
    }
}
