import QtQuick 2.9
import Clackpad 1.0

// What the keyboard has learned: each word with how often it was typed, and a way to forget it.
ListView {
    id: list

    property var look
    property real unit: 18
    property bool sure: false

    clip: true
    model: clackpadEngine.words
    boundsBehavior: Flickable.StopAtBounds

    /// The list is made anew after every change; it should not jump back to its top.
    function change(edit) {
        var y = contentY;
        edit();
        forceLayout();
        contentY = Math.max(0, Math.min(y, contentHeight - height));
    }

    delegate: Item {
        width: list.width
        height: Math.round(list.unit * 2.5)
        Text {
            anchors { left: parent.left; right: count.left; rightMargin: list.unit; verticalCenter: parent.verticalCenter }
            elide: Text.ElideRight
            text: modelData.word
            color: list.look.ink
            font.pixelSize: Math.round(list.unit * 0.95)
        }
        Text {
            id: count
            anchors { right: forget.left; rightMargin: list.unit * 0.3; verticalCenter: parent.verticalCenter }
            text: modelData.count > 0 ? modelData.count + "×" : "kept as typed"
            color: list.look.dim
            font.pixelSize: Math.round(list.unit * 0.8)
        }
        IconButton {
            id: forget
            objectName: "forget_" + modelData.word
            anchors { right: parent.right; rightMargin: -list.unit * 0.5 }
            width: list.unit * 2.2
            height: parent.height
            size: list.unit
            name: "close"
            label: "Forget " + modelData.word
            color: list.look.dim
            onClicked: { var word = modelData.word; list.change(function () { clackpadEngine.forgetWord(word); }); }
        }
    }

    footer: Item {
        width: list.width
        height: list.count > 1 ? list.unit * 3.6 : 0
        visible: list.count > 1
        Text {
            objectName: "forgetAll"
            anchors { left: parent.left; verticalCenter: parent.verticalCenter }
            text: list.sure ? "Tap again to forget them all" : "Forget all"
            color: list.look.danger
            font.pixelSize: Math.round(list.unit * 0.95)
            MouseArea {
                anchors { fill: parent; margins: -list.unit * 0.6 }
                onClicked: {
                    if (list.sure) clackpadEngine.forgetAllWords();
                    list.sure = !list.sure;
                }
            }
        }
    }

    Text {
        anchors.centerIn: parent
        visible: list.count === 0
        text: "Nothing learned yet"
        color: list.look.dim
        font.pixelSize: Math.round(list.unit * 0.95)
    }
}
