.pragma library
.import "ContractionRules.js" as ContractionRulesModule
.import "CasingRules.js" as CasingRulesModule

// Host-agnostic core typing engine — QML/JS port of iOS's TypingEngine.swift
// (see that file's doc comment for the full design rationale: this is a
// fresh, host-agnostic design, not a line-for-line port of Android's
// NativeTypingEngine, which is built around Android-specific InputConnection
// plumbing that has no Maliit equivalent).
//
// The host (QML InputContext) owns the real text document and cursor; this
// engine only tracks the word buffer it's told about via onCharacter/
// onWordBoundary/onBackspaceWithinWord, and returns an edit instruction
// ({type:"insert", text} or {type:"replace", deleteCount, text}) for the
// host to apply. Call reset() whenever the cursor moves for a reason other
// than this engine's own edits.

/**
 * @param {object} autocorrect an Autocorrect instance (see Autocorrect.js)
 * @param {object} casing a CasingRulesModule.CasingRules instance
 * @param {object} suggest a Suggest instance (see Suggest.js)
 * @constructor
 */
function TypingEngine(autocorrect, casing, suggest) {
    this.autocorrect = autocorrect;
    this.casing = casing;
    this.suggestEngine = suggest;
    this.autocapEnabled = true;
    this.autocorrectEnabled = true;
    this.doubleSpacePeriodEnabled = true;
    this.currentWord = "";
    this.atSentenceStart = true;
    this._prevWordWasCasingEntry = false;
    this._justCommittedWordWithSpace = false;
}

Object.defineProperty(TypingEngine.prototype, "dictionaryWords", {
    get: function () { return this.autocorrect.words(); }
});

TypingEngine.prototype.reset = function (atSentenceStart) {
    this.currentWord = "";
    this.atSentenceStart = atSentenceStart !== false;
    this._prevWordWasCasingEntry = false;
    this._justCommittedWordWithSpace = false;
};

/** Returns {type:"insert", text} when autocap should upper-case ch, else null
 *  (host inserts ch unmodified). */
TypingEngine.prototype.onCharacter = function (ch) {
    this._justCommittedWordWithSpace = false;
    var isLower = ch === ch.toLowerCase() && ch !== ch.toUpperCase();
    var shouldCap = this.autocapEnabled && this.atSentenceStart && this.currentWord.length === 0 && isLower;
    var toInsert = shouldCap ? ch.toUpperCase() : ch;
    this.currentWord += toInsert;
    this.atSentenceStart = false;
    return shouldCap ? { type: "insert", text: toInsert } : null;
};

TypingEngine.prototype.onBackspaceWithinWord = function () {
    this._justCommittedWordWithSpace = false;
    if (this.currentWord.length > 0) {
        this.currentWord = this.currentWord.slice(0, -1);
    }
};

/** Returns an edit for the correction cascade (contraction -> casing/
 *  Microslop -> autocorrect), or null if no fix applies. */
TypingEngine.prototype.onWordBoundary = function (breaker) {
    var word = this.currentWord;
    var lower = word.toLowerCase();
    var result = null;

    if (this.autocorrectEnabled && word.length > 0) {
        var contractionFix = ContractionRulesModule.fixFor(lower);
        if (contractionFix) {
            result = { type: "replace", deleteCount: word.length, text: contractionFix + breaker };
        } else if (CasingRulesModule.isEligibleShape(word)) {
            var microslop = this.casing.microslopFor(lower);
            if (microslop) {
                result = { type: "replace", deleteCount: word.length, text: microslop + breaker };
            } else {
                var casingFix = this.casing.casingFixFor(lower, this._prevWordWasCasingEntry);
                if (casingFix) {
                    result = { type: "replace", deleteCount: word.length, text: casingFix + breaker };
                }
            }
        }
        if (!result) {
            var fix = this.autocorrect.correctionFor(lower);
            if (fix) {
                var firstChar = word.charAt(0);
                var isUpper = firstChar === firstChar.toUpperCase() && firstChar !== firstChar.toLowerCase();
                var cased = isUpper ? fix.charAt(0).toUpperCase() + fix.slice(1) : fix;
                result = { type: "replace", deleteCount: word.length, text: cased + breaker };
            }
        }
    }

    if (breaker === "." || breaker === "!" || breaker === "?") this.atSentenceStart = true;
    this._justCommittedWordWithSpace = (breaker === " ");
    this._prevWordWasCasingEntry = this.casing.isCasingEntry(lower);
    this.currentWord = "";
    return result;
};

/** Two spaces in a row: returns the double-space-to-period edit, or null. */
TypingEngine.prototype.onSecondSpace = function () {
    if (!this.doubleSpacePeriodEnabled || !this._justCommittedWordWithSpace) return null;
    this._justCommittedWordWithSpace = false;
    this.atSentenceStart = true;
    return { type: "replace", deleteCount: 1, text: ". " };
};

TypingEngine.prototype.candidates = function (max, restWhenEmpty) {
    return this.suggestEngine.suggest(this.currentWord, max || 12, !!restWhenEmpty);
};
