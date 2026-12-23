.pragma library

// The board: which keys each layer has and where they go. Plain data and arithmetic, no Qt types, so
// tests/core.test.js runs this very file under Node.

var LETTERS_ROWS = [
    ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
    ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
    ["z", "x", "c", "v", "b", "n", "m"]
];

var SYMBOLS_ROWS_1 = [
    ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
    ["-", "/", ":", ";", "(", ")", "$", "&", "@", "\""],
    [".", ",", "?", "!", "'"]
];

var SYMBOLS_ROWS_2 = [
    ["[", "]", "{", "}", "#", "%", "^", "*", "+", "="],
    ["_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"],
    [".", ",", "?", "!", "'"]
];

// What holding a key offers, the likeliest first.
var ALTERNATES = {
    q: "1", w: "2", e: "3éèêëēę", r: "4", t: "5", y: "6ýÿ", u: "7üúùûū", i: "8íîïìī", o: "9öóôòõøœ", p: "0",
    a: "áàâäãåæā", s: "ßśš", d: "ð", l: "ł", z: "žźż", c: "çćč", n: "ñń",
    ".": "…•", ",": ";", "?": "¿", "!": "¡", "'": "’‘`", "\"": "”“„«»", "-": "–—", "$": "₹€£¥", "0": "°",
    "/": "\\", "&": "§", "(": "[{<", ")": "]}>", "€": "₹", "+": "±", "=": "≠≈", "*": "×", "%": "‰"
};

// Field kinds, as KeyboardEngine::FieldKind numbers them.
var TEXT = 0, NUMBER = 1, PHONE = 2, EMAIL = 3, URL = 4;

function layerForField(kind) {
    return kind === NUMBER ? "number" : kind === PHONE ? "phone" : "letters";
}

function chr(c) { return { kind: "char", text: c, w: 1 }; }
function act(kind, label, w) { return { kind: kind, text: label, w: w }; }

function bottomRow(switchTo, label, fieldKind) {
    var left = fieldKind === EMAIL ? "@" : fieldKind === URL ? "/" : ",";
    return [act("layer:" + switchTo, label, 1.5), chr(left), act("space", "", 5), chr("."), act("enter", "", 1.5)];
}

/// The rows of a layer, each a list of { kind, text, w }. Every layer has Backspace, Return and a way out.
function rowsFor(layer, fieldKind) {
    var rows;
    if (layer === "number" || layer === "phone") {
        var phone = layer === "phone";
        rows = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"]].map(function (r) { return r.map(chr); });
        rows[0].push(act("back", "", 1));
        rows[1].push(chr(phone ? "+" : "-"));
        rows[2].push(chr(phone ? "*" : ","));
        rows.push([act("layer:letters", "abc", 1), chr("0"), chr(phone ? "#" : "."), act("enter", "", 1)]);
        return rows;
    }
    if (layer === "letters") {
        rows = LETTERS_ROWS.map(function (r) { return r.map(chr); });
        rows[2] = [act("shift", "", 1.5)].concat(rows[2], [act("back", "", 1.5)]);
        rows.push(bottomRow("symbols1", "123", fieldKind));
        return rows;
    }
    var second = layer === "symbols2";
    rows = (second ? SYMBOLS_ROWS_2 : SYMBOLS_ROWS_1).map(function (r) { return r.map(chr); });
    rows[2].forEach(function (k) { k.w = 1.4; });
    rows[2] = [act(second ? "layer:symbols1" : "layer:symbols2", second ? "123" : "#+=", 1.5)].concat(rows[2], [act("back", "", 1.5)]);
    rows.push(bottomRow("letters", "abc", fieldKind));
    return rows;
}

/// Places a layer in a width × height box: each key gets the cell { x, y, width, height } a touch counts for.
/// Cells of a row meet, so there is no dead space between keys, and the end keys own the margin beside them.
/// The first three rows have a bar of `fret` pixels above their caps, which counts as part of the keys under it.
function place(layer, fieldKind, width, height, fret) {
    var rows = rowsFor(layer, fieldKind), keys = [];
    var units = 0;
    rows.forEach(function (row) { units = Math.max(units, weight(row)); });
    fret = fret || 0;
    var bars = Math.min(3, rows.length), y = 0;
    var unit = width / units, rowHeight = (height - bars * fret) / rows.length;
    rows.forEach(function (row, r) {
        var bar = r < bars ? fret : 0;
        var margin = (width - weight(row) * unit) / 2, x = margin;
        row.forEach(function (k, i) {
            var w = k.w * unit;
            var left = i === 0 ? 0 : x, right = i === row.length - 1 ? width : x + w;
            keys.push({
                kind: k.kind, text: k.text, x: left, y: y, width: right - left, height: rowHeight + bar,
                capX: x, capY: y + bar, capWidth: w, capHeight: rowHeight // the drawn key
            });
            x += w;
        });
        y += rowHeight + bar;
    });
    return { keys: keys, unit: unit, rowHeight: rowHeight, frets: fret > 0 ? bars : 0 };
}

function weight(row) { return row.reduce(function (n, k) { return n + k.w; }, 0); }

function keyAt(keys, x, y) {
    for (var i = 0; i < keys.length; i++) {
        var k = keys[i];
        if (x >= k.x && x < k.x + k.width && y >= k.y && y < k.y + k.height) return i;
    }
    return -1;
}

/// letter -> [x, y] of its drawn key, for the glide decoder.
function letterCenters(keys) {
    var out = {};
    keys.forEach(function (k) {
        if (k.kind === "char" && /^[a-z]$/.test(k.text)) out[k.text] = [k.capX + k.capWidth / 2, k.capY + k.capHeight / 2];
    });
    return out;
}

function alternatesFor(key, upper) {
    if (key.kind !== "char" || !ALTERNATES.hasOwnProperty(key.text)) return [];
    return ALTERNATES[key.text].split("").map(function (c) { return upper && c !== "ß" ? c.toUpperCase() : c; });
}
