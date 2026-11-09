#!/usr/bin/env node
// Converts upstream multilingual dictionary sources into Clackpad's bundled,
// shard-per-lookup on-disk format. Driven by scripts/build_multilang_dict.sh --
// that script does the fetching, hashing and manifest writing; this one only
// ever reads local files and writes local files, so it is deterministic and
// re-runnable with no network of its own.
//
// NOTHING HERE RUNS AT APP RUNTIME. Every artifact this emits is committed into
// the Shared-Libraries-asoc submodule and merged into the APK as an asset. The
// "No new network egress. Ever." rule is about the shipped app; a build-time
// data-prep script that a human runs by hand is the same category as
// scripts/refresh_model_catalogue.sh.
//
// ── Row format ───────────────────────────────────────────────────────────────
// Deliberately the SAME format as the existing English assets/defs/<a-z>.txt,
// so keyboard.html's parseDefPayload and DictionaryActivity's parsePayload work
// on it unchanged:
//
//     word \t sense \x1e sense \x1e sense
//     sense = pos \x1f gloss \x1f synonyms \x1f antonyms \x1f reading
//
// Field 4 (`reading`) is the one deliberate EXTENSION: kana for Japanese,
// tone-marked pinyin for Chinese, empty for the European languages. It is
// appended, not inserted, precisely so the existing parsers -- which read
// fields 0..3 and ignore the rest -- keep working on these files verbatim. A
// payload of "=lemma" is an alias hop, same convention as the English corpus.
//
// ── Sharding ─────────────────────────────────────────────────────────────────
// The English corpus shards on the headword's first letter (a-z). That is
// unusable for CJK, Hangul and Arabic: there is no "first letter", and the
// natural analogue -- one shard per Unicode block -- is wildly unbalanced (the
// CJK Unified Ideographs block alone would be a single 4 MB shard, which defeats
// the entire point of sharding).
//
// Instead: sort every headword by UTF-16 code-unit order, then cut the sorted
// list into CONTIGUOUS runs of at most SHARD_TARGET_BYTES. Each run becomes
// s00.txt, s01.txt, ...; index.json records the first headword of each shard.
// A lookup binary-searches index.json for the last boundary <= the query and
// fetches exactly that one shard.
//
// Why contiguous-and-balanced rather than a hash bucket (the other obvious
// script-agnostic option): both give even shard sizes, but hashing destroys
// locality. Looking up several related kanji in a row -- which is exactly what
// someone browsing stroke order does -- lands in the same shard here, and the
// existing 3-shard LRU cache turns those into free lookups. Under hashing every
// query is a uniformly random shard and that cache never hits.
//
// UTF-16 code-unit order specifically (not codepoint order, not locale collation)
// because it is what all three consumers already do for free and identically:
// JavaScript's default Array#sort on strings, JavaScript's `<`, and Kotlin's
// String.compareTo. Picking anything else would mean hand-writing a matching
// comparator in two languages and getting it wrong once.
import { readFileSync, writeFileSync, mkdirSync, readdirSync, createReadStream } from 'node:fs';
import { createInterface } from 'node:readline';
import { join, basename } from 'node:path';

/** Target uncompressed bytes per shard. Chosen to sit in the same ballpark as
 *  the existing English shards (assets/defs/*.txt run ~250-650 KB) so the
 *  fetch-one-shard cost the design is built around stays what it already is. */
const SHARD_TARGET_BYTES = 420 * 1024;

const RS = '\x1e';   // between senses
const US = '\x1f';   // between fields within a sense

// ── shared helpers ───────────────────────────────────────────────────────────

/** Strip the separators our own format uses out of free text, plus tabs and
 *  newlines. An upstream gloss containing a raw \x1f would silently corrupt
 *  every field after it, so this is a correctness guard, not cosmetics. */
function clean(s) {
  return String(s == null ? '' : s)
    .replace(/[\t\n\r\x1e\x1f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

/** Serialise one entry's senses into the payload half of a row. */
function payload(senses) {
  return senses.map(sn => {
    const f = [sn.pos || '', sn.gloss || '', (sn.syn || []).join(','),
               (sn.ant || []).join(','), sn.reading || ''];
    while (f.length && f[f.length - 1] === '') f.pop();   // drop trailing empties
    return f.join(US);
  }).join(RS);
}

/**
 * Write `entries` (Map headword -> payload string) as balanced contiguous
 * shards plus index.json. See the sharding note at the top of this file.
 */
function writeShards(entries, outDir, label) {
  mkdirSync(outDir, { recursive: true });
  const words = [...entries.keys()].sort();          // UTF-16 code-unit order
  const bounds = [];
  let shard = 0, buf = [], bytes = 0, total = 0;

  const flush = () => {
    if (!buf.length) return;
    const name = 's' + String(shard).padStart(2, '0') + '.txt';
    writeFileSync(join(outDir, name), buf.join('\n') + '\n');
    total += bytes; shard++; buf = []; bytes = 0;
  };

  for (const w of words) {
    const row = w + '\t' + entries.get(w);
    // Start a new shard BEFORE appending, so `bounds` always records the real
    // first headword of the shard that is about to receive this row.
    if (bytes && bytes + row.length > SHARD_TARGET_BYTES) flush();
    if (!buf.length) bounds.push(w);
    buf.push(row);
    bytes += Buffer.byteLength(row) + 1;
  }
  flush();

  writeFileSync(join(outDir, 'index.json'), JSON.stringify({ bounds }));
  const kb = Math.round(total / 1024);
  console.log(`  ${label}: ${words.length} headwords -> ${shard} shards, ${kb} KB (index ${bounds.length})`);
  return { headwords: words.length, shards: shard, bytes: total };
}

// ── JMdict (Japanese) ────────────────────────────────────────────────────────
// EDRDG, CC BY-SA 4.0. The full file is 218,660 entries / 63 MB of XML; we keep
// only entries carrying a <ke_pri>/<re_pri> priority marker. That is upstream's
// own "this word is actually common" signal (news/ichi/spec/gai/nfXX) and is the
// same subset scriptin/jmdict-simplified ships as its "-common" build. It is the
// right cut for a keyboard: the long tail is archaic and rare readings nobody
// looks up, and keeping it would roughly triple the asset for no user-visible
// gain. "We are not a native Japanese dictionary."
function buildJmdict(srcPath, outDir) {
  const xml = readFileSync(srcPath, 'utf8');
  const entries = new Map();
  let kept = 0, skipped = 0;

  for (const m of xml.matchAll(/<entry>([\s\S]*?)<\/entry>/g)) {
    const e = m[1];
    if (!/_pri>/.test(e)) { skipped++; continue; }      // not a common entry
    kept++;

    const kebs = [...e.matchAll(/<keb>(.*?)<\/keb>/g)].map(x => clean(x[1]));
    const rebs = [...e.matchAll(/<reb>(.*?)<\/reb>/g)].map(x => clean(x[1]));
    const reading = rebs[0] || '';

    const senses = [];
    for (const sm of e.matchAll(/<sense>([\s\S]*?)<\/sense>/g)) {
      if (senses.length >= 3) break;                    // 3 senses, as WordNet rows do
      const s = sm[1];
      const glosses = [...s.matchAll(/<gloss(?:\s[^>]*)?>(.*?)<\/gloss>/g)]
        .map(x => clean(x[1])).filter(Boolean).slice(0, 3);
      if (!glosses.length) continue;
      // <pos> arrives as an XML entity ref (&adj-i;, &n;, &v5r;) because JMdict
      // declares them in its internal DTD. We never expand that DTD, so take the
      // entity name itself and fold it to the app's n/v/adj/adv vocabulary.
      const posRaw = (s.match(/<pos>&(.*?);<\/pos>/) || [])[1] || '';
      senses.push({ pos: jmPos(posRaw), gloss: glosses.join('; '), reading });
    }
    if (!senses.length) continue;

    // Index under every kanji spelling AND every reading, so both 食べる and
    // たべる find the entry. Readings that collide with a real kanji headword
    // never overwrite it.
    const heads = kebs.length ? kebs : rebs;
    for (const h of heads) if (h && !entries.has(h)) entries.set(h, payload(senses));
    for (const r of rebs) {
      if (!r || entries.has(r)) continue;
      // A kana row for a kanji-spelled entry is an alias, not a duplicate copy.
      entries.set(r, kebs.length ? '=' + kebs[0] : payload(senses));
    }
  }
  console.log(`  JMdict: kept ${kept} common entries, skipped ${skipped} rare`);
  return writeShards(entries, outDir, 'ja');
}

function jmPos(t) {
  if (!t) return '';
  if (t === 'n' || t.startsWith('n-')) return 'n';
  if (t.startsWith('v')) return 'v';
  if (t.startsWith('adj')) return 'adj';
  if (t.startsWith('adv')) return 'adv';
  return t;
}

// ── CC-CEDICT (Chinese Simplified) ───────────────────────────────────────────
// CC BY-SA 4.0. Line format: `trad simp [pin1 yin1] /gloss/gloss/`.
// Indexed under the SIMPLIFIED headword (the product ships zh-Hans); the
// traditional form is added as an alias row when it differs, so a user pasting
// traditional text still resolves.
// `maxLen` caps how long a headword may be, in characters. CC-CEDICT's 124,935
// entries are dominated by long proper-noun phrases and full idiom glosses
// ("Tsinghua University Department of ..."), which are not what anyone types
// into a keyboard's lookup box. Capping at 4 keeps every single character, every
// two-character word and every four-character chengyu -- the whole of what a
// learner actually looks up -- and drops the phrasebook tail. This is the
// "subset aggressively; we are not a native Chinese dictionary" cut.
function buildCedict(srcPath, outDir, maxLen = 4) {
  const entries = new Map();
  let n = 0, dropped = 0;
  for (const line of readFileSync(srcPath, 'utf8').split('\n')) {
    if (!line || line[0] === '#') continue;
    const m = line.match(/^(\S+)\s+(\S+)\s+\[([^\]]*)\]\s+\/(.*)\/\s*$/);
    if (!m) continue;
    const [, trad, simp, pinyin, defs] = m;
    if ([...simp].length > maxLen) { dropped++; continue; }
    const glosses = defs.split('/').map(clean).filter(Boolean).slice(0, 3);
    if (!glosses.length) continue;
    n++;
    const reading = pinyinToneMarks(pinyin);
    const senses = glosses.map(g => ({ pos: '', gloss: g, reading }));
    if (!entries.has(simp)) entries.set(simp, payload(senses));
    if (trad !== simp && !entries.has(trad)) entries.set(trad, '=' + simp);
  }
  console.log(`  CC-CEDICT: ${n} entries kept, ${dropped} over ${maxLen} chars dropped`);
  return writeShards(entries, outDir, 'zh');
}

/** CC-CEDICT writes pinyin with trailing tone digits (`hao3`). Rendering that
 *  raw looks like a serial number; the tone mark is what a learner reads. Tone
 *  placement follows the standard rule: a/e win outright, the o of "ou" takes
 *  it, otherwise it lands on the last vowel. u: is the ü digraph. */
const TONE_ROWS = {
  a: 'āáǎàa', e: 'ēéěèe', i: 'īíǐìi',
  o: 'ōóǒòo', u: 'ūúǔùu', 'ü': 'ǖǘǚǜü',
};
function pinyinToneMarks(s) {
  return s.split(/\s+/).map(syl => {
    const m = syl.match(/^([A-Za-zü:]+?)([1-5])$/);
    if (!m) return syl.replace(/u:/g, 'ü');
    let [, body, tone] = m;
    body = body.replace(/u:/g, 'ü').replace(/U:/g, 'Ü');
    const t = Number(tone);
    if (t === 5) return body;                     // neutral tone: no mark
    const lower = body.toLowerCase();
    let idx = -1;
    if (lower.includes('a')) idx = lower.indexOf('a');
    else if (lower.includes('e')) idx = lower.indexOf('e');
    else if (lower.includes('ou')) idx = lower.indexOf('o');
    else { for (let i = lower.length - 1; i >= 0; i--) if ('aeiouü'.includes(lower[i])) { idx = i; break; } }
    if (idx < 0) return body;
    const row = TONE_ROWS[lower[idx]];
    if (!row) return body;
    return body.slice(0, idx) + row[t - 1] + body.slice(idx + 1);
  }).join(' ');
}

// ── Kaikki / Wiktextract (European + Korean + Arabic) ────────────────────────
// CC BY-SA 4.0, machine-extracted from Wiktionary. Used INSTEAD of FreeDict for
// every European language: see the licence audit in NOTICE.md -- FreeDict's
// deu-eng and ara-eng are GPL-2.0-or-later, which is not a licence we can put
// inside a proprietary APK, and its fra-eng / spa-eng are 0.1-0.2 MB stubs that
// would have been dishonest to call "supported" anyway.
//
// The upstream .jsonl is 0.5-1.1 GB because every record carries etymology,
// inflection tables, pronunciation and citations. We keep four fields and throw
// the rest away, streaming line-by-line so peak memory stays flat rather than
// holding a gigabyte of JSON.
//
// `freqPath` is the size lever. Wiktionary's German extract alone yields 228k
// headwords / 2.9 MB compressed, and six languages of that would blow the whole
// APK budget on its own. Gating on hermitdave/FrequencyWords' top-50k keeps the
// words a person actually meets in the wild and drops the archaic-and-inflected
// tail. For scale, the bundled English WordNet corpus is 78k headwords, so a
// frequency-gated ~40-50k per foreign language is the same order of coverage,
// not a stub. Headwords are matched case-insensitively because the frequency
// lists are lowercased and German nouns are not.
function buildKaikki(srcPath, lang, outDir, freqPath, freqTopN = 200000) {
  return new Promise((resolve, reject) => {
    const byWord = new Map();
    let lines = 0, used = 0, gated = 0;
    let freq = null;
    if (freqPath) {
      // The lists are frequency-ordered, so "top N ranks" is just the first N
      // lines. The `_full` lists run to ~1.2M entries and their tail is
      // subtitle typos and OCR noise, which is why this is capped rather than
      // taken whole.
      freq = new Set();
      for (const l of readFileSync(freqPath, 'utf8').split('\n')) {
        const w = (l.split(' ')[0] || '').trim().toLowerCase();
        if (w) freq.add(w);
        if (freq.size >= freqTopN) break;
      }
      console.log(`  frequency gate: top ${freq.size} words`);
    }
    const rl = createInterface({ input: createReadStream(srcPath, 'utf8'), crlfDelay: Infinity });

    rl.on('line', line => {
      if (!line.trim()) return;
      lines++;
      let d;
      try { d = JSON.parse(line); } catch { return; }
      const w = clean(d.word);
      // Skip multi-word phrases and anything absurdly long: a keyboard's lookup
      // is a single word, and phrases are most of what makes these files huge.
      if (!w || w.length > 40 || /\s/.test(w)) return;
      if (freq && !freq.has(w.toLowerCase())) { gated++; return; }
      const pos = kaikkiPos(d.pos);
      const senses = [];
      for (const s of (d.senses || [])) {
        if (senses.length >= 3) break;
        const g = clean((s.glosses || [])[0]);
        // Wiktionary form-of stubs ("plural of Haus") are noise for a learner
        // looking a word up; the lemma row already carries the real definition.
        if (!g || /^(plural|genitive|dative|accusative|inflection|past participle|form) of /i.test(g)) continue;
        // Definitions, readings and stroke order ONLY -- no synonym/antonym data.
        // Wiktextract does carry per-sense synonyms, but thesaurus coverage is
        // wildly uneven across these languages and warrants its own sourcing
        // decisions rather than riding along on the definition corpus. Leaving
        // fields 2 and 3 empty keeps the row format identical to the English
        // corpus (which does populate them) without shipping half a thesaurus.
        senses.push({ pos, gloss: g });
      }
      if (!senses.length) return;
      used++;
      // One word can appear once per part of speech; merge, capped at 3 senses.
      const prev = byWord.get(w);
      if (prev) { for (const sn of senses) if (prev.length < 3) prev.push(sn); }
      else byWord.set(w, senses);
    });

    rl.on('close', () => {
      const entries = new Map();
      for (const [w, senses] of byWord) entries.set(w, payload(senses));
      console.log(`  Kaikki ${lang}: ${lines} records read, ${used} kept, ${gated} below frequency gate`);
      resolve(writeShards(entries, outDir, lang));
    });
    rl.on('error', reject);
  });
}

function kaikkiPos(p) {
  switch (p) {
    case 'noun': case 'name': return 'n';
    case 'verb': return 'v';
    case 'adj': return 'adj';
    case 'adv': return 'adv';
    default: return p || '';
  }
}

// ── KanjiVG (Japanese stroke order) ──────────────────────────────────────────
// CC BY-SA 3.0, Ulrich Apel. Each kanji is an SVG whose <path> elements are
// already in stroke order, which is the whole reason this renders as an
// animation cheaply: we keep the `d` attributes in document order and drop
// every other byte of the file (the DTD, the grouping metadata, the stroke-
// number text layer -- all of which we do not draw).
//
// Only the base glyph per character is kept. KanjiVG also ships variant files
// (05f10-Kaisho.svg and friends) for calligraphic forms; those are a different
// product than "show me how to write this" and would inflate the asset for no
// benefit here.
function buildKanjiVG(kanjiDir, outDir) {
  const entries = new Map();
  let n = 0;
  for (const f of readdirSync(kanjiDir)) {
    if (!f.endsWith('.svg')) continue;
    const stem = basename(f, '.svg');
    if (stem.includes('-')) continue;                       // variant form
    const cp = parseInt(stem, 16);
    if (!Number.isFinite(cp)) continue;
    const ch = String.fromCodePoint(cp);
    const svg = readFileSync(join(kanjiDir, f), 'utf8');
    const paths = [...svg.matchAll(/<path[^>]*\sd="([^"]+)"/g)].map(m => m[1].trim());
    if (!paths.length) continue;
    n++;
    entries.set(ch, paths.join(US));
  }
  console.log(`  KanjiVG: ${n} characters`);
  return writeShards(entries, outDir, 'stroke');
}

// ── word lists (autocorrect / suggestions) ───────────────────────────────────
// hermitdave/FrequencyWords, MIT. `<lang>_50k.txt` is "word count" per line,
// already frequency-ordered. We keep the word column, drop anything with a
// digit or punctuation, and cap the list -- ordering is the valuable part, so
// truncating the tail is the correct way to trade size for coverage.
function buildWordList(srcPath, outPath, cap) {
  const out = [];
  const seen = new Set();
  for (const line of readFileSync(srcPath, 'utf8').split('\n')) {
    const w = (line.split(' ')[0] || '').trim();
    if (!w || w.length > 30 || seen.has(w)) continue;
    if (/[\d\p{P}\p{S}]/u.test(w)) continue;
    seen.add(w); out.push(w);
    if (out.length >= cap) break;
  }
  mkdirSync(join(outPath, '..'), { recursive: true });
  writeFileSync(outPath, out.join('\n') + '\n');
  console.log(`  wordlist ${basename(outPath)}: ${out.length} words`);
  return { words: out.length };
}

// ── CLI ──────────────────────────────────────────────────────────────────────
const [, , cmd, ...args] = process.argv;
const run = async () => {
  switch (cmd) {
    case 'jmdict':   return buildJmdict(args[0], args[1]);
    case 'cedict':   return buildCedict(args[0], args[1], Number(args[2] || 4));
    case 'kaikki':   return await buildKaikki(args[0], args[1], args[2], args[3], Number(args[4] || 200000));
    case 'kanjivg':  return buildKanjiVG(args[0], args[1]);
    case 'wordlist': return buildWordList(args[0], args[1], Number(args[2] || 100000));
    default:
      console.error('usage: multilang_dict.mjs <jmdict|cedict|kaikki|kanjivg|wordlist> ...');
      process.exit(2);
  }
};
run().catch(e => { console.error(e); process.exit(1); });
