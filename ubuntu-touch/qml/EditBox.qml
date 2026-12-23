import QtQuick 2.9

// Text the board writes into: the page of a note, or a field of the app. The host's edits come in through
// insert(), erase() and moveBy(); the box says when the user moved the caret.
Flickable {
    id: box

    property var look
    property real unit: 18
    property bool current: false
    property bool oneLine: false
    property string placeholder: ""
    property alias name: edit.objectName
    readonly property alias text: edit.text
    readonly property alias length: edit.length
    readonly property alias cursor: edit.cursorPosition
    readonly property alias selected: edit.selectedText
    property bool ours: false
    signal tapped()
    signal edited()
    signal moved()

    contentWidth: width
    contentHeight: Math.max(height, edit.height)
    clip: true

    function selecting() { return edit.selectionStart !== edit.selectionEnd; }
    function before() { return edit.getText(0, selecting() ? edit.selectionStart : edit.cursorPosition); }

    /// Changes the text for the engine, without telling it that the caret moved by itself.
    function change(how) {
        ours = true;
        how();
        ours = false;
        edited();
    }

    /// Replaces the text; the caret goes to its end.
    function put(text) {
        ours = true;
        edit.text = text;
        edit.cursorPosition = edit.length;
        ours = false;
    }

    function insert(text) {
        if (oneLine) text = text.replace(/\s*\n\s*/g, " ");
        change(function () {
            if (selecting()) edit.remove(edit.selectionStart, edit.selectionEnd);
            edit.insert(edit.cursorPosition, text);
        });
    }

    /// Takes away `count` characters before the caret, or the selection.
    function erase(count) {
        var whole = false;
        change(function () {
            if (selecting()) {
                edit.remove(edit.selectionStart, edit.selectionEnd);
                whole = true;
                return;
            }
            for (var i = 0; i < count; i++) {
                var end = edit.cursorPosition;
                if (end === 0) break;
                var start = padHost.step(edit.text, end, -1);
                if (end - start > 1) whole = true;
                edit.remove(start, end);
            }
        });
        if (whole) Qt.callLater(moved); // the engine took one character off its copy; give it the real text
    }

    function moveBy(steps) {
        for (var i = 0; i < Math.abs(steps); i++) edit.cursorPosition = padHost.step(edit.text, edit.cursorPosition, steps < 0 ? -1 : 1);
    }

    function caretMoved() { if (!ours) moved(); }

    // Read-only keeps the phone's own keyboard away; every edit comes from the board.
    TextEdit {
        id: edit
        width: box.width
        height: Math.max(box.height, contentHeight)
        readOnly: true
        cursorVisible: box.current
        selectByMouse: false
        textFormat: TextEdit.PlainText
        wrapMode: TextEdit.Wrap
        verticalAlignment: box.oneLine ? TextEdit.AlignVCenter : TextEdit.AlignTop
        color: box.look.ink
        selectionColor: box.look.accent
        selectedTextColor: box.look.page
        font.pixelSize: Math.round(box.unit * 1.05)
        cursorDelegate: Rectangle {
            width: Math.max(2, box.unit * 0.1)
            color: box.look.accent
            visible: box.current
            SequentialAnimation on opacity {
                running: box.current && Qt.application.state === Qt.ApplicationActive
                loops: Animation.Infinite
                PauseAnimation { duration: 500 }
                NumberAnimation { to: 0; duration: 60 }
                PauseAnimation { duration: 400 }
                NumberAnimation { to: 1; duration: 60 }
            }
        }
        onCursorPositionChanged: box.caretMoved()
        onSelectionStartChanged: box.caretMoved()
        onSelectionEndChanged: box.caretMoved()
        onCursorRectangleChanged: {
            if (cursorRectangle.y < box.contentY) box.contentY = cursorRectangle.y;
            else if (cursorRectangle.y + cursorRectangle.height > box.contentY + box.height)
                box.contentY = cursorRectangle.y + cursorRectangle.height - box.height;
        }
        MouseArea {
            anchors.fill: parent
            onClicked: { box.tapped(); edit.deselect(); edit.cursorPosition = edit.positionAt(mouse.x, mouse.y); }
            onDoubleClicked: { edit.cursorPosition = edit.positionAt(mouse.x, mouse.y); edit.selectWord(); }
        }
    }

    Text {
        visible: edit.length === 0
        width: box.width
        height: box.oneLine ? box.height : implicitHeight
        verticalAlignment: Text.AlignVCenter
        elide: Text.ElideRight
        text: box.placeholder
        color: box.look.dim
        font.pixelSize: edit.font.pixelSize
    }
}
