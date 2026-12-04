.pragma library

// Autocorrect — the Ubuntu Touch/QML port of Clackpad's autocorrect core.
// Mirrors Android's Autocorrect.kt (itself a port of the original
// keyboard.html JS engine) and iOS's Autocorrect.swift function-for-function,
// so all three platforms agree on what gets corrected and why.
//
// Pure JS, no Qt types: this file only ever touches plain strings/objects/
// arrays, so it can be unit-tested with a plain JS test runner as well as
// from QML.

var MISSING_RANK = 1000000000;

var DEFAULT_KEY_ADJ = {
    q: "was", w: "qeasd", e: "wrsdf", r: "etdfg",
    t: "ryfgh", y: "tughj", u: "yihjk", i: "uojkl",
    o: "ipkl", p: "ol",
    a: "qwszx", s: "qweadzxc", d: "wersfxcv", f: "ertdgcv",
    g: "rtyfhv", h: "tyugjb", j: "yuihkbn", k: "uiojlbnm",
    l: "iopknm",
    z: "asx", x: "asdzc", c: "sdfxv", v: "dfgc",
    b: "hjkn", n: "jklbm", m: "kln",
};

// Insertion order matches Android's LinkedHashMap (i.e. the original JS
// object literal's own key order) — load-bearing for bestCorrection()'s
// contraction-stem scan, and JS objects preserve string-key insertion order
// in all engines this app targets.
var TYPO = {
    teh: "the", adn: "and", hte: "the", taht: "that",
    wnat: "want", wiht: "with",
    recieve: "receive", seperate: "separate",
    definately: "definitely", occured: "occurred",
    untill: "until", becuase: "because", freind: "friend",
    thier: "their", alot: "a lot",
    tommorow: "tomorrow", wich: "which", youre: "you’re",
    dont: "don’t", cant: "can’t",
    wont: "won’t", im: "I’m", ive: "I’ve",
    ill: "I’ll", doesnt: "doesn’t", didnt: "didn’t",
    isnt: "isn’t", wasnt: "wasn’t", couldnt: "couldn’t",
    shouldnt: "shouldn’t", wouldnt: "wouldn’t",
    thats: "that’s", whats: "what’s", lets: "let’s",
    gonna: "gonna", realy: "really",
    becasue: "because", beleive: "believe", wierd: "weird",
    agian: "again", thnx: "thanks",
    youll: "you’ll", youve: "you’ve", youd: "you’d",
    theyre: "they’re", theyll: "they’ll",
    theyve: "they’ve", theyd: "they’d",
    weve: "we’ve", hes: "he’s", shes: "she’s",
    havent: "haven’t", hasnt: "hasn’t", hadnt: "hadn’t",
    arent: "aren’t", werent: "weren’t",
    mustnt: "mustn’t", theres: "there’s",
    heres: "here’s", wheres: "where’s",
    couldve: "could’ve", shouldve: "should’ve",
    wouldve: "would’ve", mightve: "might’ve",
    mustve: "must’ve",
    aint: "ain’t", oclock: "o’clock", yall: "y’all",
    cmon: "c’mon", whove: "who’ve", whos: "who’s",
    hows: "how’s",
    ans: "and", nad: "and", tge: "the", thw: "the",
    jsut: "just", waht: "what", cna: "can",
    nto: "not", yuo: "you",
};

var TYPO_KEYS = Object.keys(TYPO);

/** Levenshtein distance between a and b, capped at maxd (returns maxd+1 if over). */
function editDistCap(a, b, maxd) {
    var la = a.length, lb = b.length;
    if (Math.abs(la - lb) > maxd) return maxd + 1;
    if (la === 0) return lb <= maxd ? lb : maxd + 1;
    var prev = [];
    for (var j = 0; j <= lb; j++) prev.push(j);
    for (var i = 1; i <= la; i++) {
        var cur = [i];
        var best = i;
        var ca = a[i - 1];
        for (j = 1; j <= lb; j++) {
            var cost = ca === b[j - 1] ? 0 : 1;
            var v = prev[j - 1] + cost;
            var del = prev[j] + 1;
            var ins = cur[j - 1] + 1;
            if (del < v) v = del;
            if (ins < v) v = ins;
            cur[j] = v;
            if (v < best) best = v;
        }
        if (best > maxd) return maxd + 1;
        prev = cur;
    }
    return prev[lb] <= maxd ? prev[lb] : maxd + 1;
}

function splitCsv(s) {
    if (!s) return [];
    return s.split(",").map(function (t) { return t.trim(); }).filter(function (t) { return t.length > 0; });
}

/** Parse the typo_map_en.txt asset: `typo<TAB>fix`, `#` comments and blank lines
 *  skipped. Same rules as Kotlin loadTypoMap / Swift parseTypoMap. */
function parseTypoMap(text) {
    var m = {};
    (text || "").split("\n").forEach(function (raw) {
        var line = raw.trim();
        if (!line || line.charAt(0) === "#") return;
        var tab = line.indexOf("\t");
        if (tab <= 0) return;
        var typo = line.substring(0, tab).trim();
        var fix = line.substring(tab + 1).trim();
        if (typo && fix && typo !== fix) m[typo] = fix;
    });
    return m;
}

/**
 * @param {object} [keyAdj] key-adjacency table, defaults to DEFAULT_KEY_ADJ.
 * @constructor
 */
function Autocorrect(keyAdj) {
    this.keyAdj = keyAdj || DEFAULT_KEY_ADJ;
    this.acStrength = "balanced";
    // Curated typo -> fix pairs from typo_map_en.txt (see parseTypoMap), consulted
    // right after TYPO at every strength. Mirrors Kotlin Autocorrect.extraTypos.
    this.extraTypos = {};
    this.noCorrectWords = {};
    this.sessionNoCorrect = {};
    this.secondLanguageWords = {};
    this._activeWords = [];
    this._activeSet = {};
    this._activeRank = null;
    this._wordByLen = {};
}

Autocorrect.prototype.words = function () { return this._activeWords; };
Autocorrect.prototype.wordSet = function () { return this._activeSet; };

Autocorrect.prototype.setDictionary = function (baseWords, extraWords) {
    var seen = {};
    for (var i = 0; i < baseWords.length; i++) seen[baseWords[i]] = true;
    var extra = [];
    (extraWords || []).forEach(function (w) {
        if (!seen[w]) { seen[w] = true; extra.push(w); }
    });
    this._activeWords = extra.length === 0 ? baseWords : baseWords.concat(extra);
    this._activeSet = {};
    this._activeWords.forEach(function (w) { this._activeSet[w] = true; }, this);
    this._activeRank = null;
    var byLen = {};
    this._activeWords.forEach(function (w) {
        if (!w.length) return;
        (byLen[w.length] || (byLen[w.length] = [])).push(w);
    });
    this._wordByLen = byLen;
};

Autocorrect.prototype.wordRank = function (w) {
    if (this._activeRank === null) {
        var rank = {};
        for (var i = 0; i < this._activeWords.length; i++) {
            var x = this._activeWords[i];
            if (!(x in rank)) rank[x] = i;
        }
        this._activeRank = rank;
    }
    return (w in this._activeRank) ? this._activeRank[w] : MISSING_RANK;
};

Autocorrect.prototype.isAdjSub = function (a, b) {
    if (a.length !== b.length) return false;
    var diff = -1;
    for (var i = 0; i < a.length; i++) {
        if (a[i] !== b[i]) {
            if (diff >= 0) return false;
            diff = i;
        }
    }
    if (diff < 0) return false;
    return (this.keyAdj[a[diff]] || "").indexOf(b[diff]) >= 0;
};

Autocorrect.prototype.fatFingerFix = function (w) {
    var bucket = this._wordByLen[w.length];
    if (!bucket) return null;
    for (var i = 0; i < bucket.length; i++) {
        if (this.isAdjSub(w, bucket[i])) return bucket[i];
    }
    return null;
};

Autocorrect.prototype.bestCorrection = function (w, maxd) {
    var best = null;
    var bestScore = Infinity;
    var lo = w.length - maxd, hi = w.length + maxd;
    for (var len = Math.max(lo, 0); len <= hi; len++) {
        var bucket = this._wordByLen[len];
        if (!bucket) continue;
        for (var i = 0; i < bucket.length; i++) {
            var x = bucket[i];
            if (x.length < 2 || x === w) continue;
            var ed = editDistCap(w, x, maxd);
            if (ed > maxd) continue;
            var adj = this.isAdjSub(w, x);
            var rank = this.wordRank(x);
            var score = (ed - (adj ? 0.5 : 0)) * 1e6 + rank;
            if (score < bestScore) {
                bestScore = score;
                best = { word: x, ed: ed, adj: adj, rank: rank };
            }
        }
    }
    for (var k = 0; k < TYPO_KEYS.length; k++) {
        var key = TYPO_KEYS[k];
        if (key.length < 3 || key === w || Math.abs(key.length - w.length) > maxd) continue;
        var ed2 = editDistCap(w, key, maxd);
        if (ed2 > maxd) continue;
        var adj2 = this.isAdjSub(w, key);
        var score2 = (ed2 - (adj2 ? 0.5 : 0)) * 1e6 + MISSING_RANK;
        if (score2 < bestScore) {
            bestScore = score2;
            best = { word: TYPO[key], ed: ed2, adj: adj2, rank: MISSING_RANK };
        }
    }
    return best;
};

Autocorrect.prototype.multiAdjFix = function (w) {
    if (w.length < 5) return null;
    var maxSlips = w.length >= 8 ? 3 : 2;
    var loose = null;
    for (var i = 0; i < this._activeWords.length; i++) {
        var x = this._activeWords[i];
        if (x.length !== w.length) continue;
        var diffs = 0, adj = 0, ok = true;
        for (var j = 0; j < w.length; j++) {
            if (w[j] !== x[j]) {
                diffs++;
                if (diffs > maxSlips) { ok = false; break; }
                if ((this.keyAdj[w[j]] || "").indexOf(x[j]) >= 0) adj++;
            }
        }
        if (!ok || diffs < 2) continue;
        if (adj === diffs) return x;
        if (loose === null && w.length >= 7 && adj >= diffs - 1 && this.wordRank(x) < 3000) loose = x;
    }
    return loose;
};

Autocorrect.prototype.correctionFor = function (w) {
    if (this.noCorrectWords[w]) return null;
    if (this.sessionNoCorrect[w]) return null;
    if (this.secondLanguageWords[w]) return null;
    if (Object.prototype.hasOwnProperty.call(TYPO, w)) return TYPO[w];
    if (Object.prototype.hasOwnProperty.call(this.extraTypos, w)) return this.extraTypos[w];
    var strength = this.acStrength || "balanced";
    if (strength === "gentle") return null;
    if (w.length < 4 || this._activeSet[w]) return null;
    var maxd = (strength === "aggressive" && w.length >= 6) ? 2 : 1;
    var c = this.bestCorrection(w, maxd);
    if (!c) return this.multiAdjFix(w);
    if (strength === "balanced") {
        if (c.ed === 1 && (c.adj || c.rank < 280)) return c.word;
        return this.multiAdjFix(w);
    }
    if (c.ed === 1) return c.word;
    if (c.ed === 2 && c.rank < 360) return c.word;
    return this.multiAdjFix(w);
};
