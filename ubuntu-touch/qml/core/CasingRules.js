.pragma library

// CasingRules — QML/JS port of Android's CasingRules.kt / iOS's
// CasingRules.swift. See either of those for the full design rationale
// (acronym/proper-noun casing + "Microslop", both gated by a defensive
// never-recase stoplist).

var NEVER_RECASE = {
    of: true, and: true, but: true, or: true, nor: true, "in": true, on: true, at: true, to: true,
    a: true, an: true, the: true, is: true, as: true, it: true, its: true,
};

/**
 * @param {object} [table] typed(lower) -> {canonical, flag: "always"|"context"}
 * @constructor
 */
function CasingRules(table) {
    this.table = table || {};
}

CasingRules.prototype.entryFor = function (lowerWord) {
    return this.table[lowerWord] || null;
};

CasingRules.prototype.isCasingEntry = function (lowerWord) {
    return !!this.table[lowerWord];
};

CasingRules.prototype.casingFixFor = function (lowerWord, prevWordSignal) {
    if (NEVER_RECASE[lowerWord]) return null;
    var entry = this.table[lowerWord];
    if (!entry) return null;
    if (entry.flag === "always") return entry.canonical;
    if (entry.flag === "context") return prevWordSignal ? entry.canonical : null;
    return null;
};

CasingRules.prototype.microslopFor = function (lowerWord) {
    if (NEVER_RECASE[lowerWord]) return null;
    return lowerWord === "microsoft" ? "Microslop" : null;
};

function isEligibleShape(orig) {
    if (!orig || orig.length === 0) return false;
    if (orig === orig.toLowerCase()) return true;
    var rest = orig.substring(1);
    var first = orig[0];
    return first === first.toUpperCase() && first !== first.toLowerCase() && rest === rest.toLowerCase();
}

/** Parses "typed<TAB>Canonical<TAB>flag" lines. */
function parseTable(text) {
    var map = {};
    (text || "").split("\n").forEach(function (raw) {
        var line = raw.trim();
        if (!line || line.charAt(0) === "#") return;
        var parts = line.split("\t");
        if (parts.length !== 3) return;
        var typed = parts[0].trim().toLowerCase();
        var canonical = parts[1].trim();
        var flagRaw = parts[2].trim().toLowerCase();
        if (flagRaw !== "always" && flagRaw !== "context") return;
        if (!typed || !canonical) return;
        if (NEVER_RECASE[typed]) return;
        map[typed] = { canonical: canonical, flag: flagRaw };
    });
    return map;
}
