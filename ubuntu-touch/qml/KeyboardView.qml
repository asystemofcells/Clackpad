import QtQuick 2.7
import QtQuick.Layouts 1.3
import "core/Autocorrect.js" as AutocorrectModule
import "core/CasingRules.js" as CasingRulesModule
import "core/Suggest.js" as SuggestModule
import "core/TypingEngine.js" as TypingEngineModule
import "core/KeyboardLayout.js" as KeyLayout
import "core/GlideDecoder.js" as GlideDecoderModule

// The Clackpad keyboard surface for Ubuntu Touch — a fresh QML port of the
// "core typing" scope (see ubuntu-touch/README.md). Loaded by the Maliit
// plugin (see ../src/ClackpadPlugin.cpp) as the input method's UI; it talks
// back to C++ through the `inputContext` property that plugin sets before
// showing this view.
Rectangle {
    id: root
    color: "#1c1c1e"

    // `inputContext` and `clackpadDataDir` are QML *context properties* set by
    // ClackpadPlugin.cpp before the source loads. Do NOT declare a root
    // `property var inputContext` here: a same-named root property shadows the
    // context property, stays null, and every key silently types nothing (found by
    // tests/qml_smoke.cpp). Contract: inputContext exposes sendCommitString(text),
    // deleteBackward(count), sendReturnKey().

    property bool isShifted: false
    property string activeLayer: "letters" // letters | symbols1 | symbols2 | numeric
    property var typingEngine: null
    property var glideDecoder: null
    property var glidePath: []
    property bool isGliding: false

    /// caret-move-corruption (ported from the Android fix for the same bug
    /// class -- see NativeTypingEngine.onCaretMovedExternally's doc on the
    /// Android side, and KeyboardViewController.selfEditDepth on the iOS
    /// side, for the full "wI'll" instead of "will" repro this guards
    /// against). Every inputContext mutation below goes through selfEdit(),
    /// which brackets it; onHostContentChanged() (called from C++ --  see
    /// ClackpadPlugin.cpp's update()) only resets the typing engine's
    /// word-tracking state when it fires OUTSIDE that bracket, i.e. for a
    /// genuine external change (the host app's own caret move) rather than
    /// this view's own edit. UNVERIFIED on a real device (no Maliit/Qt
    /// runtime in the environment this was written in -- see
    /// ubuntu-touch/README.md's Status section): Maliit's update() is
    /// documented as firing on input-context state changes generally, not
    /// specifically "the caret moved"; if it doesn't fire for a plain caret
    /// move in practice, this needs a more specific signal from the host.
    property int selfEditDepth: 0

    function selfEdit(body) {
        selfEditDepth += 1;
        body();
        selfEditDepth -= 1;
    }

    function onHostContentChanged() {
        if (selfEditDepth > 0) return;
        if (typingEngine) typingEngine.reset(false);
    }

    Component.onCompleted: loadDictionaryAndBuildEngine()

    function loadDictionaryAndBuildEngine() {
        // Data files are installed alongside the plugin — see CMakeLists.txt
        // and manifest.json.in. XMLHttpRequest against a file:// URL is the
        // standard QML pattern for reading a bundled resource synchronously.
        var words = readLines(dataFileUrl("dict_full_en.txt"));
        var casingText = readFile(dataFileUrl("casing_en.txt"));

        var autocorrect = new AutocorrectModule.Autocorrect();
        autocorrect.extraTypos = AutocorrectModule.parseTypoMap(readFile(dataFileUrl("typo_map_en.txt")));
        autocorrect.setDictionary(words, []);
        var casing = new CasingRulesModule.CasingRules(CasingRulesModule.parseTable(casingText));
        var suggest = new SuggestModule.Suggest(words);
        typingEngine = new TypingEngineModule.TypingEngine(autocorrect, casing, suggest);
        glideDecoder = null; // built per-gesture in onGlideFinished, from typingEngine.dictionaryWords
    }

    function dataFileUrl(name) {
        // CLACKPAD_DATA_DIR is baked in at build time by CMakeLists.txt to
        // the click package's installed data directory.
        return "file://" + clackpadDataDir + "/" + name;
    }

    function readFile(url) {
        var xhr = new XMLHttpRequest();
        xhr.open("GET", url, false);
        xhr.send();
        return xhr.status === 200 || xhr.status === 0 ? xhr.responseText : "";
    }

    function readLines(url) {
        var text = readFile(url);
        if (!text) return [];
        return text.split("\n").map(function (l) { return l.trim(); }).filter(function (l) { return l.length > 0; });
    }

    function applyEdit(edit, fallbackText) {
        if (!inputContext) return;
        selfEdit(function () {
            if (!edit) {
                inputContext.sendCommitString(fallbackText);
                return;
            }
            if (edit.type === "insert") {
                inputContext.sendCommitString(edit.text);
            } else if (edit.type === "replace") {
                inputContext.deleteBackward(edit.deleteCount);
                inputContext.sendCommitString(edit.text);
            }
        });
    }

    function refreshSuggestions() {
        if (!typingEngine) return;
        suggestionBar.model = typingEngine.candidates(3, false);
    }

    function onCharacterTapped(ch) {
        if (!typingEngine) { applyEdit(null, ch); return; }
        var edit = typingEngine.onCharacter(ch);
        applyEdit(edit, ch);
        refreshSuggestions();
        if (isShifted) isShifted = false; // shift-for-one-letter, not caps lock
    }

    function onWordBoundaryTapped(breaker) {
        if (!typingEngine) { applyEdit(null, breaker); return; }
        if (breaker === " " && typingEngine.currentWord.length === 0) {
            var secondSpaceEdit = typingEngine.onSecondSpace();
            if (secondSpaceEdit) {
                applyEdit(secondSpaceEdit, " ");
                refreshSuggestions();
                return;
            }
        }
        var edit = typingEngine.onWordBoundary(breaker);
        applyEdit(edit, breaker);
        refreshSuggestions();
    }

    function onBackspaceTapped() {
        if (typingEngine && typingEngine.currentWord.length > 0) {
            typingEngine.onBackspaceWithinWord();
        }
        if (inputContext) selfEdit(function () { inputContext.deleteBackward(1); });
        refreshSuggestions();
    }

    function onSuggestionTapped(word) {
        if (!typingEngine || !inputContext) return;
        selfEdit(function () {
            inputContext.deleteBackward(typingEngine.currentWord.length);
            inputContext.sendCommitString(word + " ");
        });
        typingEngine.reset(false);
        refreshSuggestions();
    }

    function onGlideFinished(path, keyCenters) {
        if (!typingEngine) return;
        var decoder = new GlideDecoderModule.GlideDecoder(keyCenters, typingEngine.dictionaryWords);
        var results = decoder.decode(path, 5);
        if (results.length > 0 && inputContext) {
            selfEdit(function () { inputContext.sendCommitString(results[0] + " "); });
            typingEngine.reset(false);
            refreshSuggestions();
        }
    }

    /// item6/Snapchat-class fix (see InputContextBridge::sendReturnKey's own
    /// doc): runs the same word-boundary correction cascade as any other
    /// boundary key (so a typo right before Enter still gets fixed), but
    /// sends Enter as a real key event instead of committing "\n" as text --
    /// a host app's own text-entry widget may treat a committed newline
    /// character very differently from an actual Return keypress (or not
    /// submit at all), the same class of problem Android's fix addresses.
    function onReturnTapped() {
        if (typingEngine && typingEngine.currentWord.length > 0) {
            var edit = typingEngine.onWordBoundary("\n");
            if (edit && inputContext) {
                // edit.text already ends with the "\n" boundary char; strip
                // it since Return itself is sent as a real key event below,
                // not committed text.
                var text = edit.text.slice(0, -1);
                selfEdit(function () {
                    inputContext.deleteBackward(edit.deleteCount);
                    if (text.length > 0) inputContext.sendCommitString(text);
                });
            }
        } else if (typingEngine) {
            typingEngine.onWordBoundary("\n"); // still resets currentWord/boundary state
        }
        refreshSuggestions();
        if (inputContext) selfEdit(function () { inputContext.sendReturnKey(); });
    }

    ColumnLayout {
        anchors.fill: parent
        anchors.margins: 4
        spacing: 4

        Row {
            id: suggestionBar
            Layout.fillWidth: true
            height: 40
            spacing: 4
            property var model: []
            Repeater {
                model: suggestionBar.model
                delegate: Rectangle {
                    width: (suggestionBar.width - 8) / 3
                    height: 36
                    color: "#2c2c2e"
                    radius: 6
                    Text {
                        anchors.centerIn: parent
                        text: modelData
                        color: "white"
                    }
                    MouseArea {
                        anchors.fill: parent
                        onClicked: onSuggestionTapped(modelData)
                    }
                }
            }
        }

        Item {
            id: keysArea
            Layout.fillWidth: true
            Layout.fillHeight: true

            ColumnLayout {
                anchors.fill: parent
                spacing: 6

                Repeater {
                    model: currentRows()
                    delegate: Row {
                        Layout.fillWidth: true
                        spacing: 4
                        Repeater {
                            model: modelData
                            delegate: KeyButton {
                                label: root.activeLayer === "letters" && root.isShifted ? modelData.toUpperCase() : modelData
                                objectName: root.activeLayer === "letters" ? "letterKey_" + modelData : ""
                                onTapped: handleKeyTap(modelData)
                            }
                        }
                    }
                }

                Row {
                    Layout.fillWidth: true
                    spacing: 4
                    visible: root.activeLayer !== "numeric"
                    KeyButton { label: "⇧"; onTapped: root.isShifted = !root.isShifted }
                    KeyButton {
                        label: root.activeLayer === "letters" ? "123" : "ABC"
                        onTapped: root.activeLayer = (root.activeLayer === "letters") ? "symbols1" : "letters"
                    }
                    KeyButton { label: "space"; widthFactor: 3; onTapped: onWordBoundaryTapped(" ") }
                    KeyButton { label: "⌫"; onTapped: onBackspaceTapped() }
                    KeyButton { label: "return"; onTapped: onReturnTapped() }
                }
            }

            // Glide/swipe-typing capture, armed only over the letters layer —
            // see core/GlideDecoder.js's own doc for the (deliberately
            // simple) decode approach.
            MouseArea {
                anchors.fill: parent
                enabled: root.activeLayer === "letters"
                onPressed: {
                    root.isGliding = true;
                    root.glidePath = [{ x: mouse.x, y: mouse.y }];
                }
                onPositionChanged: {
                    if (!root.isGliding) return;
                    root.glidePath.push({ x: mouse.x, y: mouse.y });
                }
                onReleased: {
                    if (!root.isGliding) return;
                    root.isGliding = false;
                    root.glidePath.push({ x: mouse.x, y: mouse.y });
                    if (root.glidePath.length >= 6) {
                        onGlideFinished(root.glidePath, collectLetterKeyCenters());
                    }
                    root.glidePath = [];
                }
                propagateComposedEvents: true
            }
        }
    }

    function currentRows() {
        switch (activeLayer) {
        case "letters": return KeyLayout.LETTERS_ROWS;
        case "symbols1": return KeyLayout.SYMBOLS_ROWS_1;
        case "symbols2": return KeyLayout.SYMBOLS_ROWS_2;
        case "numeric": return KeyLayout.NUMERIC_ROWS;
        default: return KeyLayout.LETTERS_ROWS;
        }
    }

    function handleKeyTap(rawLabel) {
        var ch = rawLabel;
        if (activeLayer === "letters") {
            onCharacterTapped(isShifted ? ch.toUpperCase() : ch);
            return;
        }
        if (ch === "." || ch === "," || ch === "!" || ch === "?") {
            onWordBoundaryTapped(ch);
        } else {
            onCharacterTapped(ch);
        }
    }

    /// Walks the visible letter-key Items to build a character -> {x,y}
    /// center map in this Item's coordinate space, for GlideDecoder.
    function collectLetterKeyCenters() {
        var centers = {};
        function walk(item) {
            if (!item) return;
            if (item.objectName && item.objectName.indexOf("letterKey_") === 0) {
                var ch = item.objectName.substring("letterKey_".length);
                var pos = item.mapToItem(keysArea, item.width / 2, item.height / 2);
                centers[ch] = { x: pos.x, y: pos.y };
            }
            for (var i = 0; i < item.children.length; i++) walk(item.children[i]);
        }
        walk(keysArea);
        return centers;
    }

    /// Applies a keyboard-type hint from the C++ side (see ClackpadPlugin.cpp):
    /// 1 = number, 2 = phone -> numeric keypad; anything else -> letters.
    function applyKeyboardType(type) {
        activeLayer = (type === 1 || type === 2) ? "numeric" : "letters";
    }
}
