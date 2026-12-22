import QtQuick 2.9

// The Clackpad app: a page to write on with the Clackpad board under it, and Copy to take the text to any
// other app. This is what an ordinary Ubuntu Touch install can run; the system-wide keyboard is the plugin.
Rectangle {
    id: pad

    readonly property var host: padHost
    readonly property alias text: page.text
    readonly property alias cursor: page.cursorPosition
    property string cleared: ""
    property bool ours: false
    readonly property real unit: Math.max(16, Math.min(width, height) / 22)

    color: "#0e0e12"
    width: 400
    height: 700

    Component.onCompleted: {
        page.text = host.saved;
        page.cursorPosition = page.length;
        report();
        clackpadEngine.startPage();
    }

    function selecting() { return page.selectionStart !== page.selectionEnd; }

    function report() { host.setBefore(page.getText(0, selecting() ? page.selectionStart : page.cursorPosition)); }

    /// The caret or the selection moved without the engine.
    function moved() {
        if (ours) return;
        report();
        clackpadEngine.pageMoved();
    }

    /// Changes the page for the engine, without telling it that the caret moved by itself.
    function change(edit) {
        ours = true;
        edit();
        ours = false;
        report();
        cleared = "";
        saveDelay.restart();
    }

    /// A character outside the basic plane is two units long; a caret in the middle of one would break it.
    function step(at, by) {
        var next = Math.max(0, Math.min(page.length, at + by));
        var c = page.text.charCodeAt(next);
        return c >= 0xDC00 && c <= 0xDFFF ? Math.max(0, next + (by < 0 ? -1 : 1)) : next;
    }

    Connections {
        target: pad.host
        onInsertRequested: pad.change(function () {
            if (pad.selecting()) page.remove(page.selectionStart, page.selectionEnd);
            page.insert(page.cursorPosition, text);
        })
        onDeleteRequested: pad.change(function () {
            if (pad.selecting()) {
                page.remove(page.selectionStart, page.selectionEnd);
                Qt.callLater(pad.moved); // the engine took one character off its copy; give it the real text
                return;
            }
            for (var i = 0; i < count; i++) {
                var end = page.cursorPosition;
                if (end > 0) page.remove(pad.step(end, -1), end);
            }
        })
        onMoveRequested: {
            for (var i = 0; i < Math.abs(steps); i++) page.cursorPosition = pad.step(page.cursorPosition, steps < 0 ? -1 : 1);
        }
    }

    Timer { id: saveDelay; interval: 400; onTriggered: pad.save() }

    function save() { saveProblem.visible = !host.save(page.text); }

    Connections {
        target: Qt.application
        onStateChanged: if (Qt.application.state !== Qt.ApplicationActive && saveDelay.running) { saveDelay.stop(); pad.save(); }
    }

    Row {
        id: bar
        anchors { left: parent.left; right: parent.right; top: parent.top; margins: pad.unit * 0.5 }
        height: pad.unit * 2.4
        spacing: pad.unit * 0.5

        Text {
            width: parent.width - 3 * (pad.unit * 4.4 + parent.spacing)
            height: parent.height
            verticalAlignment: Text.AlignVCenter
            elide: Text.ElideRight
            text: "Clackpad"
            color: "#f2f2f2"
            font { pixelSize: pad.unit; bold: true }
        }

        Repeater {
            model: ["copy", "paste", "clear"]
            delegate: Rectangle {
                readonly property bool usable: modelData === "paste" || page.length > 0 || (modelData === "clear" && pad.cleared !== "")
                objectName: modelData + "Button"
                width: pad.unit * 4.4
                height: bar.height
                radius: pad.unit * 0.4
                color: area.pressed ? "#4b4470" : "#24222e"
                opacity: usable ? 1 : 0.4
                Text {
                    anchors.centerIn: parent
                    text: modelData === "copy" ? (copied.running ? "Copied" : "Copy") : modelData === "paste" ? "Paste" : pad.cleared !== "" ? "Undo" : "Clear"
                    color: "#f2f2f2"
                    font.pixelSize: pad.unit * 0.85
                }
                MouseArea { id: area; anchors.fill: parent; enabled: parent.usable; onClicked: pad.press(modelData) }
            }
        }
    }

    Timer { id: copied; interval: 1500 }

    function press(name) {
        if (name === "copy") {
            host.copy(page.selectedText !== "" ? page.selectedText : page.text);
            copied.restart();
        } else if (name === "paste") {
            var clip = host.clipboard();
            if (clip !== "") {
                host.insertRequested(clip);
                clackpadEngine.startPage();
            }
        } else {
            var back = cleared, was = page.text;
            change(function () {
                page.text = back;
                page.cursorPosition = page.length;
            });
            if (back === "") cleared = was;
            clackpadEngine.startPage();
        }
    }

    Flickable {
        id: scroll
        anchors { left: parent.left; right: parent.right; top: bar.bottom; bottom: board.top; margins: pad.unit * 0.5 }
        contentWidth: width
        contentHeight: Math.max(height, page.height)
        clip: true

        // Read-only keeps the phone's own keyboard away; every edit comes from the board below.
        TextEdit {
            id: page
            objectName: "page"
            width: scroll.width
            height: Math.max(scroll.height, contentHeight)
            readOnly: true
            cursorVisible: true
            selectByMouse: false
            textFormat: TextEdit.PlainText
            wrapMode: TextEdit.Wrap
            color: "#f2f2f2"
            font.pixelSize: pad.unit * 1.05
            cursorDelegate: Rectangle { width: Math.max(2, pad.unit * 0.1); color: "#8e7bff" }
            onCursorPositionChanged: pad.moved()
            onSelectionStartChanged: pad.moved()
            onSelectionEndChanged: pad.moved()
            onCursorRectangleChanged: {
                if (cursorRectangle.y < scroll.contentY) scroll.contentY = cursorRectangle.y;
                else if (cursorRectangle.y + cursorRectangle.height > scroll.contentY + scroll.height)
                    scroll.contentY = cursorRectangle.y + cursorRectangle.height - scroll.height;
            }
            MouseArea {
                anchors.fill: parent
                onClicked: { page.deselect(); page.cursorPosition = page.positionAt(mouse.x, mouse.y); }
                onDoubleClicked: { page.cursorPosition = page.positionAt(mouse.x, mouse.y); page.selectWord(); }
            }
        }

        Text {
            visible: page.length === 0
            width: scroll.width
            wrapMode: Text.Wrap
            text: "Write here, then Copy and paste it into any app. What you write stays on this device."
            color: "#8c889c"
            font.pixelSize: pad.unit * 1.05
        }
    }

    Text {
        id: saveProblem
        objectName: "saveProblem"
        anchors { left: parent.left; right: parent.right; bottom: board.top; margins: pad.unit * 0.5 }
        visible: false
        text: "This page could not be saved. Copy it before you close the app."
        wrapMode: Text.Wrap
        color: "#ff5c5c"
        font.pixelSize: pad.unit * 0.85
    }

    KeyboardView {
        id: board
        objectName: "board"
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom }
        height: Math.round(pad.height >= pad.width ? Math.min(pad.height * 0.42, pad.width * 0.75) : pad.height * 0.55)
    }
}
