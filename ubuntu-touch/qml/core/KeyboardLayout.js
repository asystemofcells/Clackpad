.pragma library

// Standard key layouts — see ios/Sources/ClackpadCore/KeyboardLayout.swift's
// doc for why this is a fresh, idiomatic layout rather than a port of
// Android Clackpad's own deeply customisable layout system.

var LETTERS_ROWS = [
    ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
    ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
    ["z", "x", "c", "v", "b", "n", "m"],
];

var SYMBOLS_ROWS_1 = [
    ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
    ["-", "/", ":", ";", "(", ")", "$", "&", "@", "\""],
    [".", ",", "?", "!", "'"],
];

var SYMBOLS_ROWS_2 = [
    ["[", "]", "{", "}", "#", "%", "^", "*", "+", "="],
    ["_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"],
    [".", ",", "?", "!", "'"],
];

var NUMERIC_ROWS = [
    ["1", "2", "3"],
    ["4", "5", "6"],
    ["7", "8", "9"],
    [".", "0", "⌫"],
];

function wantsNumericKeypad(isNumberField, isPhoneField) {
    return !!(isNumberField || isPhoneField);
}
