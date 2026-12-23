import QtQuick 2.9
import Clackpad 1.0
import "core/KeyboardLayout.js" as Board
import "core/Looks.js" as Looks

// The Clackpad board on Ubuntu Touch: suggestion strip, letters, two symbol pages, number and phone pads, and
// a panel with emoji, snippets, the clipboard history and the settings. The host (the Maliit plugin or the
// Clackpad app) puts a KeyboardEngine on the context as `clackpadEngine` and its UserData as `clackpadUser`;
// this file decides which key a finger means, the engine decides what the key does to the text.
Item {
    id: root

    property var engine: clackpadEngine
    readonly property var user: clackpadUser
    readonly property var look: Looks.of(user.look)
    property bool inApp: false
    property string page: "letters"
    property string panel: "" // emoji, snippets, clips, settings or words; empty while the keys are up
    property int shift: 0 // 0 off, 1 for the next letter, 2 caps lock
    readonly property bool upper: page === "letters" && shift > 0
    readonly property int fieldKind: engine ? engine.fieldKind : Board.TEXT
    // Pixels per unit of the design, whose letter keys are 120 wide and about 150 high.
    readonly property real unit: Math.max(0.01, Math.min(keys.width / 1200, keys.height / 700))
    readonly property real fret: look.fret > 0 ? Math.round(Math.max(5, Math.min(look.fret * unit, keys.height * 0.05))) : 0
    readonly property var board: Board.place(page, fieldKind, keys.width, keys.height, fret)
    signal openSnippets() // the app's page for them

    property int holdDelay: 380
    property int repeatDelay: 400
    property int repeatInterval: 55
    property int doubleTapTime: 350

    // ---- state of the fingers on the board
    property var touches: ({})      // point id -> what that finger is doing
    property var held: []           // indexes of the keys drawn as pressed
    property var holding: null      // the touch whose hold timer runs
    property var popup: null        // { choices, x, y } while a held key offers its alternates
    property int popupChosen: 0
    property bool typing: false
    property bool lastWants: false
    property real lastShiftAt: 0

    implicitWidth: 360
    implicitHeight: 270

    Component.onCompleted: startField()

    Connections {
        target: root.engine
        onFieldStarted: root.startField()
        onChanged: root.followCapitals()
    }

    function startField() {
        dropTouches();
        panel = "";
        page = Board.layerForField(fieldKind);
        shift = 0;
        lastWants = false;
        if (engine) engine.capsLock = false;
        followCapitals();
    }

    /// The engine asks for a capital at the start of a sentence. A shift the user pressed is only used up by
    /// a key, never by news from the host.
    function followCapitals() {
        if (!engine) return;
        var wants = engine.wantsCapital;
        if (shift !== 2 && (typing || wants !== lastWants)) shift = wants ? 1 : 0;
        lastWants = wants;
    }

    /// Runs one change to the text.
    function act(change) {
        if (!engine) return;
        typing = true;
        change();
        typing = false;
    }

    function pressShift() {
        var now = Date.now();
        if (shift === 2) shift = 0;
        else if (now - lastShiftAt < doubleTapTime) shift = 2;
        else shift = shift === 1 ? 0 : 1;
        lastShiftAt = now;
        if (engine) engine.capsLock = shift === 2;
    }

    function fire(key) {
        if (key.kind === "char") act(function () { engine.typeText(root.upper ? key.text.toUpperCase() : key.text); });
        else if (key.kind === "enter") act(function () { engine.enter(); });
        else if (key.kind === "space") {
            act(function () { engine.space(); });
            if (page === "symbols1" || page === "symbols2") page = "letters";
        }
    }

    // ---- fingers

    function press(id, x, y) {
        var index = Board.keyAt(board.keys, x, y);
        if (index < 0) return;
        finishOthers();
        engine.feel();
        var key = board.keys[index];
        var t = { index: index, key: key, mode: "key", startX: x, startY: y, x: x, path: [x, y], steps: 0 };
        touches[id] = t;
        if (key.kind === "back") {
            t.mode = "repeat";
            act(function () { engine.backspace(); });
            repeatTimer.interval = repeatDelay;
            repeatTimer.restart();
        } else if (key.kind === "shift") {
            t.mode = "done";
            pressShift();
        } else if (key.kind.indexOf("layer:") === 0) {
            delete touches[id]; // the key is gone with its layer
            page = key.kind.substring(6);
        } else if (key.kind === "char") {
            holding = t;
            holdTimer.restart();
        }
        showHeld();
    }

    function move(id, x, y) {
        var t = touches[id];
        if (!t) return;
        t.x = x;
        if (t.mode === "alternates") {
            popupChosen = Math.max(0, Math.min(popup.choices.length - 1, Math.floor((x - popup.x) / board.unit)));
        } else if (t.mode === "caret") {
            var steps = Math.trunc((x - t.startX) / (board.unit * 0.5));
            if (steps !== t.steps) {
                var by = steps - t.steps;
                t.steps = steps;
                act(function () { engine.moveCaret(by); });
            }
        } else if (t.mode === "glide") {
            t.path.push(x, y);
        } else if (t.mode === "key") {
            t.path.push(x, y);
            var dx = x - t.startX, dy = y - t.startY, far = Math.sqrt(dx * dx + dy * dy);
            if (t.key.kind === "space" && Math.abs(dx) > board.unit * 0.8) {
                t.mode = "caret";
                t.startX = x;
            } else if (page === "letters" && /^[a-z]$/.test(t.key.text) && far > board.unit * 0.9) {
                t.mode = "glide";
                stopHold(t);
                showHeld();
            }
        }
    }

    function release(id) {
        var t = touches[id];
        if (!t) return;
        delete touches[id];
        stopHold(t);
        if (t.mode === "repeat") repeatTimer.stop();
        else if (t.mode === "key") fire(t.key);
        else if (t.mode === "alternates") {
            var choice = popup.choices[popupChosen];
            popup = null;
            act(function () { engine.typeText(choice); });
        } else if (t.mode === "glide") {
            act(function () { engine.glide(t.path, Board.letterCenters(board.keys), board.unit, root.shift === 1); });
        }
        showHeld();
    }

    /// The next key goes down before the last one is up: type the last one now, so the order is kept.
    function finishOthers() {
        for (var id in touches) {
            var t = touches[id];
            if (t.mode === "key") {
                t.mode = "done";
                stopHold(t);
                fire(t.key);
            }
        }
    }

    function dropTouches() {
        touches = {};
        popup = null;
        holding = null;
        held = [];
        holdTimer.stop();
        repeatTimer.stop();
    }

    function stopHold(t) {
        if (holding !== t) return;
        holding = null;
        holdTimer.stop();
    }

    function showHeld() {
        var now = [];
        for (var id in touches) if (touches[id].mode !== "glide") now.push(touches[id].index);
        held = now;
    }

    /// The likeliest choice opens under the finger, so letting go without sliding takes it. The others go to
    /// the right of it, or to the left where the board ends.
    function openPopup(t) {
        var choices = Board.alternatesFor(t.key, upper);
        if (choices.length === 0) return;
        var left = t.key.capX + (t.key.capWidth - board.unit) / 2, width = choices.length * board.unit;
        var toTheLeft = left + width > keys.width;
        if (toTheLeft) {
            choices.reverse();
            left += board.unit - width;
        }
        t.mode = "alternates";
        popupChosen = toTheLeft ? choices.length - 1 : 0;
        popup = { choices: choices, x: Math.max(0, left), y: Math.max(strip.visible ? -strip.height : 0, t.key.y - board.rowHeight) };
    }

    Timer {
        id: holdTimer
        interval: root.holdDelay
        onTriggered: {
            var t = root.holding;
            root.holding = null;
            if (t && t.mode === "key") root.openPopup(t);
        }
    }

    Timer {
        id: repeatTimer
        repeat: true
        onTriggered: {
            interval = root.repeatInterval;
            root.act(function () { root.engine.backspace(); });
        }
    }

    // ---- what is drawn

    BoardArt { anchors.fill: parent; part: "deck"; look: root.look.id; unit: root.unit }

    Item {
        id: strip
        objectName: "strip"
        readonly property string undo: root.engine ? root.engine.undoWord : ""
        readonly property var words: {
            var list = root.engine ? root.engine.suggestions : [], out = [];
            if (undo !== "") out.push({ word: undo, undo: true });
            for (var i = 0; i < list.length && out.length < 3; i++) out.push({ word: list[i], undo: false });
            return out;
        }
        readonly property real unit: height / 2.6
        anchors { left: parent.left; right: parent.right; top: parent.top }
        height: Math.round(root.height * 0.16)
        visible: root.page !== "number" && root.page !== "phone"

        Repeater {
            model: root.panel === "" ? strip.words : []
            delegate: Item {
                objectName: "chip_" + index
                x: index * width
                width: (strip.width - tools.width) / 3
                height: strip.height
                Rectangle {
                    anchors.left: parent.left
                    anchors.verticalCenter: parent.verticalCenter
                    width: 1
                    height: parent.height * 0.4
                    color: root.look.stripLine
                    visible: index > 0
                }
                Text {
                    anchors { fill: parent; margins: 6 }
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    elide: Text.ElideMiddle
                    text: modelData.undo ? "“" + modelData.word + "”" : modelData.word
                    color: modelData.undo ? root.look.accent : root.look.strip
                    font.pixelSize: Math.max(1, Math.round(strip.height * 0.4))
                }
                MouseArea {
                    anchors.fill: parent
                    onClicked: {
                        var chip = modelData; // the strip, and this delegate with it, changes under the call
                        root.act(function () { if (chip.undo) root.engine.undoCorrection(); else root.engine.pick(chip.word); });
                    }
                }
            }
        }

        IconButton {
            id: tools
            objectName: "tools"
            anchors.right: parent.right
            width: height
            height: parent.height
            size: height * 0.46
            visible: root.panel === ""
            name: "emoji"
            label: "Emoji and more"
            color: root.look.strip
            onClicked: { root.dropTouches(); root.panel = "emoji"; }
        }

        // While a panel is open the strip holds its tabs, the way back to the keys and Backspace.
        Row {
            anchors { fill: parent; leftMargin: strip.unit * 0.3; rightMargin: strip.unit * 0.3 }
            visible: root.panel !== ""
            Repeater {
                model: ["keys", "emoji", "snippets", "clips", "settings", "back"]
                delegate: Item {
                    readonly property bool chosen: modelData === root.panel || (modelData === "settings" && root.panel === "words")
                    objectName: "tab_" + modelData
                    width: parent.width / 6
                    height: strip.height
                    Text {
                        anchors.centerIn: parent
                        visible: modelData === "keys"
                        text: "abc"
                        color: root.look.strip
                        font.pixelSize: Math.round(strip.unit * 0.95)
                    }
                    IconButton {
                        anchors.fill: parent
                        size: height * 0.46
                        name: modelData === "keys" ? "" : modelData === "snippets" ? "snippet" : modelData === "clips" ? "clip" : modelData
                        label: modelData === "keys" ? "Letters" : modelData === "back" ? "Backspace" : modelData
                        color: parent.chosen ? root.look.accent : root.look.strip
                        onClicked: {
                            if (modelData === "back") { root.engine.feel(); root.act(function () { root.engine.backspace(); }); }
                            else root.panel = modelData === "keys" ? "" : modelData;
                        }
                    }
                }
            }
        }
    }

    Loader {
        id: panelLoader
        objectName: "panel"
        anchors { fill: keys; leftMargin: strip.unit * (root.panel === "emoji" ? 0.4 : 1.2); rightMargin: anchors.leftMargin }
        sourceComponent: root.panel === "emoji" ? emojiPanel : root.panel === "snippets" ? snippetsPanel : root.panel === "clips" ? clipsPanel
            : root.panel === "settings" ? settingsPanel : root.panel === "words" ? wordsPanel : null
    }
    Component {
        id: emojiPanel
        EmojiPad { look: root.look; unit: strip.unit; onPicked: { root.engine.feel(); root.act(function () { root.engine.putEmoji(emoji); }); } }
    }
    Component {
        id: snippetsPanel
        SnippetsList {
            look: root.look
            unit: strip.unit
            emptyText: root.inApp ? "Add a snippet" : "Add snippets in the Clackpad app"
            onPicked: root.act(function () { root.engine.putSnippet(text); })
            MouseArea { anchors.fill: parent; enabled: root.inApp && parent.count === 0; visible: enabled; onClicked: root.openSnippets() }
        }
    }
    Component { id: clipsPanel; ClipsList { look: root.look; unit: strip.unit; onPicked: root.act(function () { root.engine.putText(text); }) } }
    Component {
        id: settingsPanel
        SettingsList {
            look: root.look
            unit: strip.unit
            inApp: root.inApp
            onOpenWords: root.panel = "words"
            onOpenSnippets: { if (root.inApp) root.openSnippets(); else root.panel = "snippets"; }
        }
    }
    Component { id: wordsPanel; WordsList { look: root.look; unit: strip.unit } }

    Item {
        id: keys
        objectName: "keys"
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom; top: strip.visible ? strip.bottom : parent.top }

        Item {
            anchors.fill: parent
            visible: root.panel === ""

            Repeater {
                model: root.board.frets
                delegate: BoardArt {
                    part: "fret"
                    look: root.look.id
                    unit: root.unit
                    bleed: Math.ceil(12 * root.unit)
                    x: 6 * root.unit - bleed
                    y: index * (root.board.rowHeight + root.fret) - bleed
                    width: keys.width - 12 * root.unit + 2 * bleed
                    height: root.fret + 2 * bleed
                }
            }

            Repeater {
                model: root.board.keys
                delegate: KeyButton {
                    x: modelData.capX
                    y: modelData.capY
                    width: modelData.capWidth
                    height: modelData.capHeight
                    look: root.look
                    unit: root.unit
                    fromRight: modelData.capX + modelData.capWidth / 2 > keys.width / 2
                    kind: modelData.kind.indexOf("layer:") === 0 ? "layer" : modelData.kind
                    label: root.upper && modelData.kind === "char" ? modelData.text.toUpperCase() : modelData.text
                    hint: root.page === "letters" && modelData.kind === "char" && modelData.y === 0 ? Board.alternatesFor(modelData, false)[0] || "" : ""
                    held: root.held.indexOf(index) >= 0
                    on: modelData.kind === "shift" && root.shift === 1
                    locked: modelData.kind === "shift" && root.shift === 2
                }
            }

            MultiPointTouchArea {
                objectName: "touch"
                anchors.fill: parent
                maximumTouchPoints: 5
                onPressed: { for (var i = 0; i < touchPoints.length; i++) root.press(touchPoints[i].pointId, touchPoints[i].x, touchPoints[i].y); }
                onUpdated: { for (var i = 0; i < touchPoints.length; i++) root.move(touchPoints[i].pointId, touchPoints[i].x, touchPoints[i].y); }
                onReleased: { for (var i = 0; i < touchPoints.length; i++) root.release(touchPoints[i].pointId); }
                onCanceled: root.dropTouches()
            }
        }

        Rectangle {
            objectName: "popup"
            visible: root.popup !== null
            x: root.popup ? root.popup.x : 0
            y: root.popup ? root.popup.y : 0
            width: root.popup ? root.popup.choices.length * root.board.unit : 0
            height: root.board.rowHeight
            radius: 14 * root.unit
            color: root.look.popup
            Row {
                Repeater {
                    model: root.popup ? root.popup.choices : []
                    delegate: Rectangle {
                        width: root.board.unit
                        height: root.board.rowHeight
                        radius: 14 * root.unit
                        color: root.popupChosen === index ? root.look.chosen : "transparent"
                        Text { anchors.centerIn: parent; text: modelData; color: root.look.popupInk; font.pixelSize: Math.max(1, Math.round(root.board.rowHeight * 0.42)) }
                    }
                }
            }
        }
    }
}
