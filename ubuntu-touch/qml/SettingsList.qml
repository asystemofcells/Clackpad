import QtQuick 2.9
import Clackpad 1.0
import "core/Looks.js" as Looks

// The settings, the same in the app and on the keyboard itself.
Flickable {
    id: list

    property var look
    property real unit: 18
    property bool inApp: false
    readonly property var user: clackpadUser
    readonly property var engine: clackpadEngine
    signal openWords()
    signal openSnippets()

    contentWidth: width
    contentHeight: column.height + unit * 2
    clip: true

    Column {
        id: column
        width: list.width

        Row {
            id: looks
            objectName: "looks"
            x: list.unit * 0.3     // room for the ring around the chosen one
            width: parent.width - 2 * x
            height: list.unit * 5.2
            readonly property real gap: list.unit * 0.6
            spacing: gap
            Repeater {
                model: Looks.ALL
                delegate: Item {
                    id: tile
                    objectName: "look_" + modelData.id
                    readonly property bool chosen: list.look.id === modelData.id
                    width: (looks.width - 4 * looks.gap) / 5
                    height: looks.height
                    Accessible.role: Accessible.RadioButton
                    Accessible.name: modelData.label
                    Accessible.checked: chosen

                    Rectangle {
                        anchors { fill: sample; margins: -Math.round(list.unit * 0.2) }
                        radius: list.unit * 0.65
                        color: "transparent"
                        border { width: Math.max(1.5, list.unit * 0.1); color: tile.chosen ? list.look.accent : "transparent" }
                    }
                    BoardArt {
                        id: sample
                        part: "deck"
                        look: modelData.id
                        unit: list.unit * 0.02
                        corner: list.unit * 0.5
                        y: list.unit * 0.4
                        width: parent.width
                        height: list.unit * 2.9
                        Row {
                            anchors.centerIn: parent
                            spacing: list.unit * 0.12
                            Repeater {
                                model: ["a", "s"]
                                delegate: BoardArt {
                                    look: tile.lookId
                                    unit: list.unit * 0.0145
                                    fromRight: index === 1
                                    width: Math.min(list.unit * 1.45, sample.width * 0.4)
                                    height: list.unit * 1.9
                                    Text { anchors.centerIn: parent; text: modelData; color: tile.legend; font.pixelSize: Math.round(list.unit * 0.8) }
                                }
                            }
                        }
                    }
                    readonly property string lookId: modelData.id
                    readonly property color legend: modelData.legend
                    Text {
                        anchors { top: sample.bottom; topMargin: list.unit * 0.45; horizontalCenter: parent.horizontalCenter }
                        text: modelData.label
                        color: tile.chosen ? list.look.ink : list.look.dim
                        font.pixelSize: Math.round(list.unit * 0.72)
                    }
                    MouseArea { anchors.fill: parent; onClicked: list.user.look = modelData.id }
                }
            }
        }

        Item {
            width: parent.width
            height: list.unit * 3.4
            Text { anchors.verticalCenter: parent.verticalCenter; text: "Key height"; color: list.look.ink; font.pixelSize: Math.round(list.unit * 0.95) }
            Row {
                anchors { right: parent.right; verticalCenter: parent.verticalCenter }
                spacing: list.unit * 0.2
                Repeater {
                    model: [{ label: "Low", height: 86 }, { label: "Normal", height: 100 }, { label: "Tall", height: 116 }]
                    delegate: Item {
                        objectName: "height_" + modelData.height
                        readonly property bool chosen: list.user.keyHeight === modelData.height
                        width: name.width + list.unit * 1.1
                        height: list.unit * 1.9
                        Accessible.role: Accessible.RadioButton
                        Accessible.name: modelData.label
                        Accessible.checked: chosen
                        Rectangle { anchors.fill: parent; radius: height / 2; color: list.look.off; visible: parent.chosen; opacity: 0.6 }
                        Text { id: name; anchors.centerIn: parent; text: modelData.label; color: parent.chosen ? list.look.ink : list.look.dim; font.pixelSize: Math.round(list.unit * 0.85) }
                        MouseArea { anchors.fill: parent; onClicked: list.user.keyHeight = modelData.height }
                    }
                }
            }
        }

        Item { width: 1; height: list.unit * 0.9 }

        SettingRow {
            objectName: "corrections"
            look: list.look; unit: list.unit
            label: "Correct words"
            on: list.user.corrections
            onClicked: list.user.corrections = !on
        }
        SettingRow {
            objectName: "suggestions"
            look: list.look; unit: list.unit
            label: "Suggest words"
            on: list.user.suggestions
            onClicked: list.user.suggestions = !on
        }
        SettingRow {
            objectName: "learning"
            look: list.look; unit: list.unit
            label: "Learn my words"
            on: list.user.learning
            onClicked: list.user.learning = !on
        }
        SettingRow {
            objectName: "vibrate"
            look: list.look; unit: list.unit
            label: "Vibrate on key press"
            note: list.engine.vibrationRefused ? "This device did not allow it" : ""
            on: list.user.vibrate
            onClicked: list.user.vibrate = !on
        }
        SettingRow {
            objectName: "keepClips"
            look: list.look; unit: list.unit
            label: "Clipboard history"
            note: list.inApp ? "Only while Clackpad is in front" : "Only while the keyboard is up"
            on: list.user.keepClips
            onClicked: list.user.keepClips = !on
        }

        Item { width: 1; height: list.unit * 0.9 }

        SettingRow {
            objectName: "words"
            look: list.look; unit: list.unit
            label: "Learned words"
            opens: true
            value: list.engine.words.length || ""
            onClicked: list.openWords()
        }
        SettingRow {
            objectName: "snippets"
            look: list.look; unit: list.unit
            label: "Snippets"
            opens: true
            value: list.user.snippets.length || ""
            onClicked: list.openSnippets()
        }
    }
}
