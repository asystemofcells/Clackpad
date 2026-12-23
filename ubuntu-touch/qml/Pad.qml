import QtQuick 2.9
import Clackpad 1.0
import "core/Looks.js" as Looks

// The Clackpad app: pages to write on with the Clackpad board under them, and ways to take the text to any
// other app. This is what an ordinary Ubuntu Touch install can run; the system-wide keyboard is the plugin.
Rectangle {
    id: pad

    readonly property var host: padHost
    readonly property var notes: padNotes
    readonly property var look: Looks.of(clackpadUser.look)
    readonly property alias text: page.text
    readonly property alias cursor: page.cursor
    readonly property bool portrait: height >= width
    readonly property real unit: Math.max(16, Math.min(width, height) / 22)
    property string sheet: ""      // notes, settings, words, snippets, snippet or share; empty on the writing page
    property var box: page         // the text the board writes into
    property var snippet: null     // the one being changed

    color: look.page
    width: 400
    height: 700
    focus: true

    Component.onCompleted: {
        show(notes.text);
        if (Qt.application.state === Qt.ApplicationActive) clackpadEngine.wake();
    }

    // ---- the text and the engine

    function report() { host.setBefore(box.before()); }

    /// The board now writes into `other`.
    function writeInto(other, plain) {
        box = other;
        report();
        if (plain) clackpadEngine.startPlain(); else clackpadEngine.startPage();
    }

    function show(text) {
        page.put(text);
        writeInto(page, false);
    }

    Connections {
        target: pad.host
        onInsertRequested: {
            if (text === "\n" && pad.box.oneLine) editor.next();
            else pad.box.insert(text);
        }
        onDeleteRequested: pad.box.erase(count)
        onMoveRequested: pad.box.moveBy(steps)
    }

    // A keyboard that is plugged in types too.
    Keys.onPressed: {
        event.accepted = true;
        if (event.key === Qt.Key_Escape || event.key === Qt.Key_Back) { if (sheet !== "") goBack(); else event.accepted = false; }
        else if (sheet !== "" && sheet !== "snippet") event.accepted = false;
        else if (event.modifiers & Qt.ControlModifier) {
            if (event.key === Qt.Key_C) copy();
            else if (event.key === Qt.Key_V) paste();
            else event.accepted = false;
        }
        else if (event.key === Qt.Key_Backspace) clackpadEngine.backspace();
        else if (event.key === Qt.Key_Return || event.key === Qt.Key_Enter) clackpadEngine.enter();
        else if (event.key === Qt.Key_Space) clackpadEngine.space();
        else if (event.key === Qt.Key_Left) clackpadEngine.moveCaret(-1);
        else if (event.key === Qt.Key_Right) clackpadEngine.moveCaret(1);
        else if (event.text !== "" && event.text >= " " && event.key !== Qt.Key_Delete) clackpadEngine.typeText(event.text);
        else event.accepted = false;
    }

    // ---- keeping it

    Timer { id: saveDelay; interval: 400; onTriggered: pad.save() }

    function save() {
        saveDelay.stop();
        if (!notes.save(page.text)) say("This note could not be saved. Copy it before you close the app.");
    }

    Connections {
        target: Qt.application
        onStateChanged: {
            if (Qt.application.state === Qt.ApplicationActive) clackpadEngine.wake();
            else {
                if (saveDelay.running) pad.save();
                clackpadEngine.rest();
            }
        }
    }

    // ---- what can be done with it

    function copy() {
        if (box.length === 0) return;
        host.copy(box.selected !== "" ? box.selected : box.text);
        say("Copied");
    }

    function paste() {
        var clip = host.clipboard();
        if (clip !== "") clackpadEngine.putText(clip);
    }

    function openNote(id) {
        if (saveDelay.running) save();
        notes.open(id);
        sheet = "";
        show(notes.text);
    }

    function removeNote(id) {
        var here = id === notes.current;
        notes.remove(id);
        if (here) show(notes.text);
        say("Note deleted", "Undo");
    }

    function goBack() {
        if (sheet === "snippet") {
            sheet = "snippets";
            writeInto(page, false);
        } else if (sheet === "words" || sheet === "snippets") sheet = "settings";
        else sheet = "";
    }

    function editSnippet(key, text) {
        snippet = { key: key, text: text };
        sheet = "snippet";
        editor.start();
    }

    /// A short message at the foot of the page, perhaps with a way to take back what it tells.
    function say(what, undo) {
        toast.text = what;
        toast.undo = undo || "";
        toastTime.interval = what.length > 40 ? 8000 : undo ? 5000 : 1500;
        toastTime.restart();
    }

    // ---- the writing page

    Row {
        id: bar
        anchors { left: parent.left; right: parent.right; top: parent.top; leftMargin: pad.unit * 0.4; rightMargin: pad.unit * 0.4; topMargin: pad.unit * 0.5 }
        height: pad.unit * 2.6

        Repeater {
            model: ["notes", "", "paste", "copy", "share", "settings"]
            delegate: IconButton {
                objectName: modelData + "Button"
                width: modelData === "" ? bar.width - 5 * pad.unit * 2.7 : pad.unit * 2.7
                height: bar.height
                size: pad.unit * 1.35
                enabled: modelData !== "" && (modelData !== "copy" && modelData !== "share" || page.length > 0)
                name: modelData
                label: modelData
                color: pad.look.ink
                onClicked: {
                    if (modelData === "copy") pad.copy();
                    else if (modelData === "paste") pad.paste();
                    else if (modelData === "share") shareMenu.visible = !shareMenu.visible;
                    else {
                        if (saveDelay.running) pad.save();
                        pad.sheet = modelData;
                    }
                }
            }
        }
    }

    EditBox {
        id: page
        name: "page"
        look: pad.look
        unit: pad.unit
        current: pad.box === page
        placeholder: "Write here"
        anchors {
            top: bar.bottom; bottom: board.top; topMargin: pad.unit * 0.6; bottomMargin: pad.unit * 0.4
            left: parent.left; right: parent.right
            leftMargin: Math.max(pad.unit * 1.2, (pad.width - pad.unit * 40) / 2); rightMargin: anchors.leftMargin
        }
        onTapped: shareMenu.visible = false
        onMoved: if (current) { pad.report(); clackpadEngine.pageMoved(); }
        onEdited: { pad.report(); saveDelay.restart(); }
    }

    KeyboardView {
        id: board
        objectName: "board"
        inApp: true
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom }
        height: Math.round((pad.portrait ? Math.min(pad.height * 0.42, pad.width * 0.75) : pad.height * 0.55) * clackpadUser.keyHeight / 100)
        onOpenSnippets: pad.sheet = "snippets"
    }

    Rectangle {
        id: shareMenu
        objectName: "shareMenu"
        visible: false
        anchors { right: parent.right; top: bar.bottom; rightMargin: pad.unit * 0.8 }
        width: pad.unit * 9.5
        height: choices.height + pad.unit
        radius: pad.unit * 0.7
        color: pad.look.popup
        Column {
            id: choices
            anchors { left: parent.left; right: parent.right; verticalCenter: parent.verticalCenter }
            Repeater {
                model: ["Share as text", "Save as a file"]
                delegate: Item {
                    objectName: "share_" + index
                    width: choices.width
                    height: pad.unit * 2.5
                    opacity: area.pressed ? 0.6 : 1
                    Text { anchors { left: parent.left; leftMargin: pad.unit; verticalCenter: parent.verticalCenter } text: modelData; color: pad.look.popupInk; font.pixelSize: Math.round(pad.unit * 0.95) }
                    MouseArea { id: area; anchors.fill: parent; onClicked: pad.share(index === 1) }
                }
            }
        }
    }

    // ---- the other pages

    Sheet {
        objectName: "notesSheet"
        anchors.fill: parent
        visible: pad.sheet === "notes"
        look: pad.look
        unit: pad.unit
        title: "Notes"
        action: "plus"
        actionLabel: "New note"
        onBack: pad.goBack()
        onAct: { pad.notes.create(); pad.sheet = ""; pad.show(""); }

        ListView {
            id: noteList
            objectName: "noteList"
            anchors.fill: parent
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            model: pad.notes.list
            delegate: Item {
                objectName: "note_" + index
                width: noteList.width
                height: Math.round(pad.unit * 3.9)
                opacity: area.pressed ? 0.6 : 1
                Column {
                    anchors { left: parent.left; right: bin.left; rightMargin: pad.unit * 0.5; verticalCenter: parent.verticalCenter }
                    spacing: pad.unit * 0.25
                    Text {
                        width: parent.width
                        elide: Text.ElideRight
                        textFormat: Text.PlainText
                        text: modelData.title
                        color: modelData.id === pad.notes.current ? pad.look.accent : pad.look.ink
                        font.pixelSize: Math.round(pad.unit * 1.05)
                    }
                    Text {
                        width: parent.width
                        elide: Text.ElideRight
                        textFormat: Text.PlainText
                        text: modelData.when + (modelData.preview !== "" ? "   " + modelData.preview : "")
                        color: pad.look.dim
                        font.pixelSize: Math.round(pad.unit * 0.8)
                    }
                }
                MouseArea { id: area; anchors.fill: parent; onClicked: pad.openNote(modelData.id) }
                IconButton {
                    id: bin
                    objectName: "removeNote_" + index
                    anchors { right: parent.right; rightMargin: -pad.unit * 0.6; verticalCenter: parent.verticalCenter }
                    width: pad.unit * 2.6
                    height: parent.height
                    size: pad.unit * 1.15
                    name: "trash"
                    label: "Delete"
                    color: pad.look.dim
                    onClicked: { var id = modelData.id; pad.removeNote(id); }
                }
            }
            Text { anchors.centerIn: parent; visible: noteList.count === 0; text: "No notes yet"; color: pad.look.dim; font.pixelSize: Math.round(pad.unit * 0.95) }
        }
    }

    Sheet {
        objectName: "settingsSheet"
        anchors.fill: parent
        visible: pad.sheet === "settings"
        look: pad.look
        unit: pad.unit
        title: "Settings"
        onBack: pad.goBack()
        Loader {
            anchors.fill: parent
            active: parent.visible
            sourceComponent: SettingsList { look: pad.look; unit: pad.unit; inApp: true; onOpenWords: pad.sheet = "words"; onOpenSnippets: pad.sheet = "snippets" }
        }
    }

    Sheet {
        objectName: "wordsSheet"
        anchors.fill: parent
        visible: pad.sheet === "words"
        look: pad.look
        unit: pad.unit
        title: "Learned words"
        onBack: pad.goBack()
        Loader { anchors.fill: parent; active: parent.visible; sourceComponent: WordsList { look: pad.look; unit: pad.unit } }
    }

    Sheet {
        objectName: "snippetsSheet"
        anchors.fill: parent
        visible: pad.sheet === "snippets"
        look: pad.look
        unit: pad.unit
        title: "Snippets"
        action: "plus"
        actionLabel: "New snippet"
        onBack: pad.goBack()
        onAct: pad.editSnippet("", "")
        SnippetsList { anchors.fill: parent; look: pad.look; unit: pad.unit; onPicked: pad.editSnippet(key, text) }
    }

    Sheet {
        id: editor
        objectName: "snippetSheet"
        anchors { left: parent.left; right: parent.right; top: parent.top; bottom: board.top }
        visible: pad.sheet === "snippet"
        look: pad.look
        unit: pad.unit
        title: pad.snippet && pad.snippet.key !== "" ? "Snippet" : "New snippet"
        action: "trash"
        actionLabel: "Delete"
        onBack: finish()
        onAct: {
            var key = pad.snippet.key;
            keyBox.put("");
            textBox.put("");
            if (key !== "") clackpadUser.removeSnippet(key);
            pad.goBack();
        }

        function start() {
            keyBox.put(pad.snippet.key);
            textBox.put(pad.snippet.text);
            pad.writeInto(keyBox, true);
        }
        /// Return goes from the shortcut to the text, and from there back to the list.
        function next() { if (pad.box === keyBox) pad.writeInto(textBox, false); else finish(); }
        function finish() {
            var key = keyBox.text, text = textBox.text;
            if (key.trim() !== "" && text.trim() !== "" && !clackpadUser.saveSnippet(pad.snippet.key, key, text)) {
                pad.say("A shortcut is one word, without =");
                return;
            }
            pad.goBack();
        }

        Column {
            width: parent.width
            spacing: pad.unit * 0.2
            EditBox {
                id: keyBox
                name: "snippetKey"
                width: parent.width
                height: pad.unit * 2.6
                look: pad.look
                unit: pad.unit
                oneLine: true
                current: pad.box === keyBox
                placeholder: "/shortcut"
                onTapped: if (!current) pad.writeInto(keyBox, true)
                onMoved: if (current) { pad.report(); clackpadEngine.pageMoved(); }
                onEdited: pad.report()
            }
            Rectangle { width: parent.width; height: 1; color: pad.look.line }
            EditBox {
                id: textBox
                name: "snippetText"
                width: parent.width
                height: pad.unit * (pad.portrait ? 4 : 2.6)
                look: pad.look
                unit: pad.unit
                oneLine: true
                current: pad.box === textBox
                placeholder: "The text it types"
                onTapped: if (!current) pad.writeInto(textBox, false)
                onMoved: if (current) { pad.report(); clackpadEngine.pageMoved(); }
                onEdited: pad.report()
            }
            Row {
                spacing: pad.unit * 1.4
                Repeater {
                    model: ["date", "time", "clipboard", "cursor"]
                    delegate: Text {
                        objectName: "token_" + modelData
                        height: pad.unit * 2.2
                        verticalAlignment: Text.AlignVCenter
                        text: modelData
                        color: pad.look.accent
                        font.pixelSize: Math.round(pad.unit * 0.9)
                        MouseArea {
                            anchors { fill: parent; leftMargin: -pad.unit * 0.6; rightMargin: -pad.unit * 0.6 }
                            onClicked: { if (pad.box !== textBox) pad.writeInto(textBox, false); clackpadEngine.putText("{" + modelData + "}"); }
                        }
                    }
                }
            }
        }
    }

    // ---- sharing

    function share(asFile) {
        shareMenu.visible = false;
        if (saveDelay.running) save();
        var text = page.selected !== "" ? page.selected : page.text;
        var file = asFile ? host.exportFile(text) : "";
        if (asFile && file.toString() === "") { say("The file could not be written"); return; }
        sharing.active = false;
        sharing.setSource("SharePage.qml", { asFile: asFile, text: text, file: file });
        sharing.active = true;
        if (sharing.status === Loader.Error) { say("Sharing is not available here"); return; }
        sheet = "share";
    }

    Rectangle {
        anchors.fill: parent
        visible: pad.sheet === "share"
        color: pad.look.page
        Loader { id: sharing; objectName: "sharing"; anchors.fill: parent }
        Connections { target: sharing.item; ignoreUnknownSignals: true; onDone: pad.sheet = "" }
    }

    // ---- messages

    Rectangle {
        id: toast
        objectName: "toast"
        property alias text: message.text
        property alias undo: undoText.text
        anchors { horizontalCenter: parent.horizontalCenter; bottom: pad.sheet === "" || pad.sheet === "snippet" ? board.top : parent.bottom; bottomMargin: pad.unit * 0.8 }
        width: Math.min(pad.width - pad.unit * 2, message.implicitWidth + pad.unit * 2.4 + (undo !== "" ? undoText.width + pad.unit * 1.4 : 0))
        height: message.height + pad.unit * 1.3
        radius: Math.min(height / 2, pad.unit * 1.3)
        color: pad.look.popup
        opacity: toastTime.running ? 1 : 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 140 } }
        Text {
            id: message
            anchors { left: parent.left; leftMargin: pad.unit * 1.2; right: toast.undo !== "" ? undoText.left : parent.right; rightMargin: pad.unit * 1.2; verticalCenter: parent.verticalCenter }
            wrapMode: Text.Wrap
            color: pad.look.popupInk
            font.pixelSize: Math.round(pad.unit * 0.9)
        }
        Text {
            id: undoText
            objectName: "undo"
            anchors { right: parent.right; rightMargin: pad.unit * 1.2; verticalCenter: parent.verticalCenter }
            visible: text !== ""
            color: pad.look.popupInk
            font { pixelSize: Math.round(pad.unit * 0.9); bold: true }
            MouseArea {
                anchors { fill: parent; margins: -pad.unit * 0.8 }
                onClicked: { toastTime.stop(); pad.notes.undoRemove(); pad.show(pad.notes.text); }
            }
        }
        Timer { id: toastTime; interval: 1500 }
    }
}
