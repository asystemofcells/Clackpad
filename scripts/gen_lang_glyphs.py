#!/usr/bin/env python3
"""Generate clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/LangGlyphData.kt.

The language tiles (Dictionary tab, Settings pickers) show one big glyph of each
language's script. Those glyphs are drawn from VECTOR OUTLINES, not from text, so
a phone whose system fonts lack CJK / Arabic / Indic coverage can never show tofu,
and a test can prove every tile actually draws ink.

The outlines are cut once, here, from the Noto Sans family (SIL Open Font
License 1.1, https://openfontlicense.org), all Bold: Noto Sans, Noto Sans Arabic,
Noto Sans Devanagari, Noto Sans Tamil and Noto Sans Malayalam (Copyright 2022 The
Noto Project Authors, https://github.com/notofonts) and Noto Sans JP / KR / SC, the
SubsetOTF builds of Noto Sans CJK (Copyright 2014-2021 Adobe,
https://github.com/notofonts/noto-cjk), and checked in as path text. No font file
is bundled. The notices are in NOTICE.md.

Usage:
    pip install fonttools
    python3 scripts/gen_lang_glyphs.py [--check] <font-dir>

<font-dir> holds the Bold TTF/OTF files named in FONTS below (where to get them, and
the exact version and SHA-256 the checked-in file was cut from, is in FONT_SOURCES).
Re-running with those fonts reproduces the checked-in file byte for byte; `--check`
does that without writing: it exits 0 when the generated text equals the file, 1 when
it differs. A font file whose SHA-256 is not the recorded one is reported (a newer
release of a font can move an outline by a unit, which is a different file, not a bug).

Fetching the fonts is a build-time step only, nothing here runs on a device. Over the
agent HTTPS proxy, with TLS verification left on:
    curl -fL -o latin.ttf  <URL from FONT_SOURCES> ...
"""
import hashlib
import os
import sys

from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.recordingPen import DecomposingRecordingPen
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(
    HERE, "..", "clackpad", "app", "src", "main", "kotlin", "xyz", "mdhv", "clackpad", "LangGlyphData.kt"
)

# font key -> file name inside <font-dir>
FONTS = {
    "latin": "latin.ttf",
    "arabic": "arabic.ttf",
    "deva": "deva.ttf",
    "tamil": "tamil.ttf",
    "mlym": "mlym.ttf",
    "jp": "jp.otf",
    "kr": "kr.otf",
    "sc": "sc.otf",
}

_NOTOFONTS = "https://raw.githubusercontent.com/notofonts/notofonts.github.io/main/fonts/"
_NOTOCJK = "https://raw.githubusercontent.com/notofonts/noto-cjk/main/Sans/SubsetOTF/"

# font key -> (download URL, family and version from the font's own name table, SHA-256 of
# the file the checked-in LangGlyphData.kt was cut from, copyright line from name ID 0).
# The URLs are branch heads, not pins: if a font is ever re-released the SHA-256 below is
# what says which file the outlines came from. Read out of the files' name tables in round 22
# (see NOTICE.md); none of the six copyright lines declares a Reserved Font Name.
FONT_SOURCES = {
    "latin": (_NOTOFONTS + "NotoSans/hinted/ttf/NotoSans-Bold.ttf",
              "Noto Sans Bold 2.015",
              "1df075a380fc7cb898acf64c1f7b3b4dd780de3caa860178bf929de35817a913",
              "Copyright 2022 The Noto Project Authors (https://github.com/notofonts/latin-greek-cyrillic)"),
    "arabic": (_NOTOFONTS + "NotoSansArabic/hinted/ttf/NotoSansArabic-Bold.ttf",
               "Noto Sans Arabic Bold 2.013",
               "4e5462d2e8be880317b9f49b5b2da109ddb6a3563d91cc604b67f3535832a555",
               "Copyright 2022 The Noto Project Authors (https://github.com/notofonts/arabic)"),
    "deva": (_NOTOFONTS + "NotoSansDevanagari/hinted/ttf/NotoSansDevanagari-Bold.ttf",
             "Noto Sans Devanagari Bold 2.007",
             "6a09c8d797cfc803d32cdc731e809424d74cbaff59f503de34ade421a08e5bc2",
             "Copyright 2022 The Noto Project Authors (https://github.com/notofonts/devanagari)"),
    "tamil": (_NOTOFONTS + "NotoSansTamil/hinted/ttf/NotoSansTamil-Bold.ttf",
              "Noto Sans Tamil Bold 2.004",
              "683682d585698b8b44da066d4903762d8aaa471bdffb919ac869753689ba3950",
              "Copyright 2022 The Noto Project Authors (https://github.com/notofonts/tamil)"),
    "mlym": (_NOTOFONTS + "NotoSansMalayalam/hinted/ttf/NotoSansMalayalam-Bold.ttf",
             "Noto Sans Malayalam Bold 2.104",
             "d5c52d4fdf019feb21cdb748573308fa5fdd94a81d5bc71c603c076207039590",
             "Copyright 2022 The Noto Project Authors (https://github.com/notofonts/malayalam)"),
    "jp": (_NOTOCJK + "JP/NotoSansJP-Bold.otf",
           "Noto Sans JP Bold 2.004",
           "1b0edfb500b73a4fa8a4fcaae1bbbd403994e08e73e3e0da37e70d3853f42c5f",
           "© 2014-2021 Adobe (http://www.adobe.com/)."),
    "kr": (_NOTOCJK + "KR/NotoSansKR-Bold.otf",
           "Noto Sans KR Bold 2.004",
           "5a6ceb287ed2fc6cfc6213144ebea68cbd94b20fc9eb873d8486493bf02d9bda",
           "© 2014-2021 Adobe (http://www.adobe.com/)."),
    "sc": (_NOTOCJK + "SC/NotoSansSC-Bold.otf",
           "Noto Sans SC Bold 2.004",
           "c6cb5a93abaa9edc8ee7463b7ebb7f42d618d40e6ed2f7a5371c97b0b64767c0",
           "© 2014-2021 Adobe (http://www.adobe.com/)."),
}

# language tile code -> (font key, code points drawn). Two-letter entries are laid side by side.
# Why each one (also in LangTiles' KDoc): the letter a reader of that language knows
# at a glance and that no other tile in the table shares.
GLYPHS = [
    ("en", "latin", [0x41]),         # A
    ("de", "latin", [0xDF]),         # sharp s
    ("fr", "latin", [0xC7]),         # C cedilla
    ("it", "latin", [0xC8]),         # E grave
    ("es", "latin", [0xD1]),         # N tilde
    ("ja", "jp", [0x3042]),          # hiragana A
    ("ko", "kr", [0xD55C]),          # hangul HAN
    ("zh", "sc", [0x4E2D]),          # CJK ZHONG
    ("ar", "arabic", [0x0639]),      # arabic AIN
    ("hi", "deva", [0x0905]),        # devanagari A
    ("pt", "latin", [0xD5]),         # O tilde
    ("nl", "latin", [0x0132]),       # IJ ligature
    ("pl", "latin", [0x0141]),       # L stroke
    ("tr", "latin", [0x011E]),       # G breve
    ("id", "latin", [0x4E, 0x79]),   # Ny, the Indonesian digraph
    ("ro", "latin", [0x0102]),       # A breve
    ("tl", "latin", [0x4E, 0x67]),   # Ng, the Tagalog digraph
    ("ta", "tamil", [0x0BA4]),       # tamil THA, first letter of the name
    ("ml", "mlym", [0x0D2E]),        # malayalam MA, first letter of the name
]

SCALE_TARGET = 1000.0


def outline(font, cps):
    """Path text for the code points [cps] (y down, baseline at y=0, x from 0, 1000 units per em) and its bounds."""
    upem = font["head"].unitsPerEm
    k = SCALE_TARGET / upem
    cmap = font.getBestCmap()
    gs = font.getGlyphSet()
    parts = []
    bounds = None
    pen_x = 0.0
    for cp in cps:
        name = cmap.get(cp)
        if name is None:
            raise SystemExit("glyph U+%04X missing" % cp)
        rec = DecomposingRecordingPen(gs)
        gs[name].draw(rec)
        bp = BoundsPen(gs)
        gs[name].draw(bp)
        adv = gs[name].width * k

        def tx(x, y, ox=pen_x):
            return (round(x * k + ox), round(-y * k))

        for op, args in rec.value:
            if op == "moveTo":
                parts.append("M%d %d" % tx(*args[0]))
            elif op == "lineTo":
                parts.append("L%d %d" % tx(*args[0]))
            elif op == "qCurveTo":
                pts = list(args)
                # TrueType implied on-curve points between consecutive off-curve ones.
                if pts[-1] is None:
                    raise SystemExit("closed all-off-curve contours are not expected here")
                offs, end = pts[:-1], pts[-1]
                for i, off in enumerate(offs):
                    if i < len(offs) - 1:
                        nxt = offs[i + 1]
                        on = ((off[0] + nxt[0]) / 2.0, (off[1] + nxt[1]) / 2.0)
                    else:
                        on = end
                    parts.append("Q%d %d %d %d" % (*tx(*off), *tx(*on)))
            elif op == "curveTo":
                a, b, c = args
                parts.append("C%d %d %d %d %d %d" % (*tx(*a), *tx(*b), *tx(*c)))
            elif op in ("closePath", "endPath"):
                parts.append("Z")
            else:
                raise SystemExit("unexpected pen op " + op)
        if bp.bounds:
            l, b, r, t = bp.bounds
            box = (l * k + pen_x, -t * k, r * k + pen_x, -b * k)
            bounds = box if bounds is None else (
                min(bounds[0], box[0]), min(bounds[1], box[1]), max(bounds[2], box[2]), max(bounds[3], box[3])
            )
        pen_x += adv
    return " ".join(parts), bounds


def generate(fdir):
    """The whole LangGlyphData.kt text for the fonts in [fdir]."""
    for key, name in FONTS.items():
        with open(os.path.join(fdir, name), "rb") as fh:
            got = hashlib.sha256(fh.read()).hexdigest()
        want = FONT_SOURCES[key][2]
        if got != want:
            print("note: %s is not the file the checked-in outlines were cut from (%s)\n"
                  "      sha256 %s, recorded %s" % (name, FONT_SOURCES[key][1], got, want), file=sys.stderr)
    fonts = {key: TTFont(os.path.join(fdir, name)) for key, name in FONTS.items()}
    lines = []
    for code, fkey, cps in GLYPHS:
        path, b = outline(fonts[fkey], cps)
        text = "".join(chr(c) if c < 0x80 else "\\u%04x" % c for c in cps)
        lines.append(
            '        "%s" to Raw("%s", %d, %d, %d, %d,\n            "%s"),' % (
                code, text,
                round(b[0]), round(b[1]), round(b[2]), round(b[3]), path)
        )
    return HEADER + "\n".join(lines) + FOOTER


def main():
    args = sys.argv[1:]
    check = "--check" in args
    args = [a for a in args if a != "--check"]
    if len(args) != 1:
        raise SystemExit(__doc__)
    src = generate(args[0])
    if check:
        with open(OUT, "r", encoding="utf-8", newline="") as f:
            have = f.read()
        if have == src:
            print("OK: %s is reproduced byte for byte (%d bytes, %d glyphs)" % (os.path.relpath(OUT), len(src.encode("utf-8")), len(GLYPHS)))
            return
        n = next((i for i, (a, b) in enumerate(zip(have, src)) if a != b), min(len(have), len(src)))
        print("DIFFERS from %s at character %d" % (os.path.relpath(OUT), n))
        raise SystemExit(1)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(src)
    print("wrote", os.path.relpath(OUT), len(src.encode("utf-8")), "bytes,", len(GLYPHS), "glyphs")


HEADER = '''package xyz.mdhv.clackpad

/**
 * GENERATED by scripts/gen_lang_glyphs.py -- do not edit by hand.
 *
 * One big glyph of each tile language's script, as vector outlines in a 1000-unit em
 * box (y down, baseline at y = 0, x from 0). Cut once from the Noto Sans family,
 * Bold weight, which is licensed under the SIL Open Font License 1.1
 * (https://openfontlicense.org): Noto Sans, Noto Sans Arabic, Noto Sans Devanagari,
 * Noto Sans Tamil and Noto Sans Malayalam (Copyright 2022 The Noto Project Authors,
 * github.com/notofonts) and Noto Sans JP / KR / SC, the SubsetOTF builds of Noto Sans
 * CJK (Copyright 2014-2021 Adobe, github.com/notofonts/noto-cjk). Only these outlines
 * are shipped, as text; no font file is bundled. The notices and the licence text are
 * in NOTICE.md; the exact font versions and checksums are in the script.
 *
 * Why outlines and not text: the system font stack decides whether a phone can draw
 * a Hangul or Arabic letter at all, and a missing glyph is a tofu box. A path cannot
 * be missing, draws identically on every ROM and in a JVM test.
 *
 * Path grammar (what [LangTiles.parsePath] reads): `M x y`, `L x y`, `Q cx cy x y`,
 * `C c1x c1y c2x c2y x y`, `Z`, separated by single spaces, integer coordinates.
 */
internal object LangGlyphData {
    /** [text] is what the outline spells (for tests and tooling); [l]..[b] is its ink box. */
    class Raw(val text: String, val l: Int, val t: Int, val r: Int, val b: Int, val path: String)

    val RAW: Map<String, Raw> = mapOf(
'''

FOOTER = '''
    )
}
'''

if __name__ == "__main__":
    main()
