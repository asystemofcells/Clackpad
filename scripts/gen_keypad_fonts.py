#!/usr/bin/env python3
"""Cuts the payment keypad's digit typefaces (res/font/kp_*.ttf) from the Google Fonts variable woff2 files.
Usage: gen_keypad_fonts.py <dir with arimo.woff2 inter.woff2 dm-sans.woff2 figtree.woff2 geist.woff2 sora.woff2 hanken-grotesk.woff2>
Needs fonttools and brotli. One static instance per font and style (c = Classic weight, h = Holo's thin weight; Figtree and
Arimo bottom out at 300 and 400), pinned to opsz 32 where a font has that axis, subset to the characters the keypad draws.
Android cannot load woff2 or use the page's variable axes the way a browser does, hence the static cuts."""
import os, sys
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer
from fontTools import subset

src_dir = sys.argv[1]
out_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../clackpad/app/src/main/res/font")
JOBS = [("arimo", "arimo", 625, "c"), ("arimo", "arimo", 400, "h"), ("inter", "inter", 600, "c"), ("inter", "inter", 200, "h"),
        ("dm-sans", "dmsans", 600, "c"), ("dm-sans", "dmsans", 250, "h"), ("figtree", "figtree", 600, "c"), ("figtree", "figtree", 300, "h"),
        ("geist", "geist", 600, "c"), ("geist", "geist", 200, "h"), ("sora", "sora", 600, "c"), ("sora", "sora", 200, "h"),
        ("hanken-grotesk", "hanken", 670, "c")]
TEXT = "0123456789.,·•Del"
for src, name, w, kind in JOBS:
    t = TTFont(os.path.join(src_dir, src + ".woff2")); t.flavor = None
    loc = {"wght": w}
    if "fvar" in t and any(a.axisTag == "opsz" for a in t["fvar"].axes): loc["opsz"] = 32
    t = instancer.instantiateVariableFont(t, loc, inplace=False)
    o = subset.Options(); o.name_IDs = ["*"]; o.notdef_outline = True; o.layout_features = ["kern"]; o.hinting = False
    s = subset.Subsetter(o); s.populate(text=TEXT); s.subset(t)
    t.save(os.path.join(out_dir, "kp_%s_%s.ttf" % (name, kind)))
