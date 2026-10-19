#!/usr/bin/env python3
"""Generate clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/LangGlyphData.kt.

The language tiles (Dictionary tab, Settings pickers) show one big glyph of each
language's script. Those glyphs are drawn from VECTOR OUTLINES, not from text, so
a phone whose system fonts lack CJK / Arabic / Indic coverage can never show tofu,
and a test can prove every tile actually draws ink.

The outlines are cut once, here, from the Noto Sans family (SIL Open Font
License 1.1, https://openfontlicense.org), all Bold: Noto Sans, Noto Sans Arabic,
Noto Sans Devanagari, Noto Sans Tamil and Noto Sans Malayalam (Copyright 2022 The
Noto Project Authors, https://github.com/notofonts) and Noto Sans CJK JP / KR / SC
(Copyright 2014-2021 Adobe, https://github.com/notofonts/noto-cjk), and checked in
as path text. No font file is bundled. The notices are in NOTICE.md.

Usage:
    pip install fonttools
    python3 scripts/gen_lang_glyphs.py <font-dir>

<font-dir> holds the Bold TTF/OTF files named in FONTS below. Re-running with the
same fonts reproduces the checked-in file byte for byte.
"""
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


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    fdir = sys.argv[1]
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
    src = HEADER + "\n".join(lines) + FOOTER
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(src)
    print("wrote", os.path.relpath(OUT), len(src), "bytes,", len(GLYPHS), "glyphs")


HEADER = '''package xyz.mdhv.clackpad

/**
 * GENERATED by scripts/gen_lang_glyphs.py -- do not edit by hand.
 *
 * One big glyph of each tile language's script, as vector outlines in a 1000-unit em
 * box (y down, baseline at y = 0, x from 0). Cut once from the Noto Sans family,
 * Bold weight, which is licensed under the SIL Open Font License 1.1
 * (https://openfontlicense.org): Noto Sans, Noto Sans Arabic, Noto Sans Devanagari,
 * Noto Sans Tamil and Noto Sans Malayalam (Copyright 2022 The Noto Project Authors,
 * github.com/notofonts) and Noto Sans CJK JP / KR / SC (Copyright 2014-2021 Adobe,
 * github.com/notofonts/noto-cjk). Only these outlines are shipped, as text; no font
 * file is bundled. The notices and the licence text are in NOTICE.md.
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
