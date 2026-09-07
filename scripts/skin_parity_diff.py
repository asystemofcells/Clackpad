#!/usr/bin/env python3
"""skin_parity_diff.py — Wave E1/skin-parity DIFF tool.

Compares the reference renders (real keyboard.html, via scripts/skin_parity_ref.mjs)
against the native Kotlin SKIN painters' renders, region by region, and produces:

  <root>/compare/<stem>.png           full-board [ref | native | diff] sheet
  <root>/compare/<stem>_regions.png   per-region [ref | native | diff] sheet
  <root>/report.json                  per-stem, per-region mean/p95/max + PASS/FLAG
  <root>/compare/INDEX.png            contact sheet of every stem's native render
  <root>/compare/INDEX.md             stems sorted by worst region

Inputs expected under <root>:
  ref/<stem>.png + ref/<stem>.json      (from scripts/skin_parity_ref.mjs)
  native/<stem>.png + native/<stem>.json (from the native-side renderer)

Both PNGs are 1637px wide, 1 design unit = 1 px, DEFAULT layout. If ref/native
heights differ, the shorter is padded with magenta at the bottom and the stem
is flagged in the report (this should never legitimately happen at the default
layout — it means the native renderer used the wrong KBH).

The JSON schema mirrors scripts/skin_parity_ref.mjs's extractAll() dump:
  {stem, combo, kbh, letters:[{row,col,ch,right,rect:{x,y,w,h}}, ...],
   bksp, enter, space, frets:[{x,y,w,h}, ...],
   capsTab, chin, bezel, fstrip, ribbon, casebg}
Rects are {x,y,w,h} in design units, relative to .cpkb's top-left, or null.
Only the REF json's rects are used to locate regions (both renders share the
same default-layout geometry by construction, so ref rects are authoritative).

Usage:
  python3 scripts/skin_parity_diff.py [--root DIR] [--only stem,stem,...]
                                       [--pass 6] [--flag 14]
  python3 scripts/skin_parity_diff.py --selftest   # synthetic self-check, no
                                                    # real renders required

Dependencies: Pillow, numpy only (no cv2/scipy).
"""
from __future__ import annotations

import argparse
import json
import shutil
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

# ── constants ────────────────────────────────────────────────────────────────

DESIGN_W = 1637
MAGENTA = (255, 0, 255, 255)
PAD = 8  # generic region padding in design units, per the task spec
SHEET_DOWNSCALE_W = 800
REGION_UPSCALE = 2
DIFF_AMPLIFY = 4

# Keys whose region gets a legend-masked score in addition to the raw one
# (mask out the central 55%x55% of the cap where the glyph sits, so cap
# SHAPE/shading is scored separately from font differences).
LEGEND_MASK_FRAC = 0.55
KEY_REGIONS = {"letterL", "letterR", "q", "p", "bksp", "enter", "space", "capsTab"}

# item3-k's acceptance bar is "zero regions above PASS, or an explicit,
# justified exception" — not "zero regions above FLAG". This is that explicit
# list: (stem, dotted sub-region name) -> a CEILING mean, set just above the
# value actually measured when the exception was written, so a genuine
# regression (the mean climbing further) still fails the run instead of
# silently riding under an open-ended pass.
#
# jelly_{black,silver}_silver / bksp.legend: keyboard.html's BKICON (9954) and
# res/drawable/ic_key_bksp.xml carry IDENTICAL path data, and KeycapPainter's
# own icon placement (drawIconDrawable's `dx = size*.06f` — see its item3-x1
# comment, which independently re-derives the reference's measured ~3.7px
# right offset from `.cpk.r svg{transform:translateX(6%)}` resolving against
# the SVG's own 62px box) already matches the reference's geometry, not an
# approximation of it. What's left is genuinely cross-renderer: the icon's
# two diagonal 45deg strokes (the "X" mark) anti-alias differently between
# Chromium's SVG rasteriser and Android's VectorDrawable/Skia rasteriser at
# this ~4.4px stroke width, which the "legend" sub-score (the un-masked
# glyph-only box, see legend_box_stats) is specifically sized to catch and
# report — see that function's own doc for why this sub-score exists at all.
# Confirmed NOT a real geometric miss: the SAME crop's "legend_masked" score
# (the surrounding cap shape/shading, excluding this glyph box) is a clean
# PASS on both stems (2.84 / 5.17 mean), and the cap's own left/right border
# edges (sampled mid-cap, away from both the icon and the top/bottom curve)
# land on the exact same pixel in ref and native. Measured mean at the time
# this exception was written: 15.54 (jelly_black_silver), 14.83
# (jelly_silver_silver) — both just over the 14.0 FLAG threshold on this one
# sub-score, on this one keyStyle, nowhere else in the 26-combo sheet.
EXCEPTIONS: dict[tuple[str, str], float] = {
    ("jelly_black_silver", "bksp.legend"): 16.5,
    ("jelly_silver_silver", "bksp.legend"): 15.8,
}

REGION_ORDER = [
    "letterL", "letterR", "q", "p", "bksp", "enter", "space",
    "fret1", "capsTab", "chin", "bezel", "deck", "deck2", "ribbon",
    # P3 — pressed-state regions: only present on a "<stem>__pressed" stem's
    # JSON (which carries these three fields and none of the normal-state
    # ones above), from scripts/skin_parity_ref.mjs's P1 capture and
    # SkinParityRenderTest's P2 render.
    "pressedF", "popup", "pressedSpace",
]


# ── small helpers ────────────────────────────────────────────────────────────

def _font(size: int) -> ImageFont.ImageFont:
    try:
        return ImageFont.truetype(
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", size
        )
    except Exception:
        return ImageFont.load_default()


FONT_SMALL = None
FONT_MED = None


def _fonts():
    global FONT_SMALL, FONT_MED
    if FONT_SMALL is None:
        FONT_SMALL = _font(13)
        FONT_MED = _font(16)
    return FONT_SMALL, FONT_MED


def load_rgba(path: Path) -> Image.Image:
    im = Image.open(path)
    if im.mode != "RGBA":
        im = im.convert("RGBA")
    return im


def pad_to_height(im: Image.Image, target_h: int) -> Image.Image:
    """Pad the bottom of im with opaque magenta up to target_h."""
    if im.height >= target_h:
        return im
    out = Image.new("RGBA", (im.width, target_h), MAGENTA)
    out.paste(im, (0, 0))
    return out


def np_rgb_premul(im: Image.Image) -> np.ndarray:
    """Return HxWx3 float array of RGB premultiplied by alpha (0..255)."""
    arr = np.asarray(im, dtype=np.float64)
    rgb = arr[..., :3]
    a = arr[..., 3:4] / 255.0
    return rgb * a


def heat_colormap(gray: np.ndarray) -> np.ndarray:
    """gray: HxW float in [0,255] -> HxWx3 uint8 heat-colored (blue->green->red)."""
    t = np.clip(gray / 255.0, 0.0, 1.0)
    r = np.clip(1.5 - np.abs(4 * t - 3), 0, 1)
    g = np.clip(1.5 - np.abs(4 * t - 2), 0, 1)
    b = np.clip(1.5 - np.abs(4 * t - 1), 0, 1)
    out = np.stack([r, g, b], axis=-1) * 255.0
    return out.astype(np.uint8)


def diff_image(ref: Image.Image, native: Image.Image) -> tuple[Image.Image, np.ndarray]:
    """Return (heat-colored RGBA diff image, raw per-pixel mean-abs-diff array HxW 0..255)."""
    assert ref.size == native.size, (ref.size, native.size)
    pr = np_rgb_premul(ref)
    pn = np_rgb_premul(native)
    absdiff = np.abs(pr - pn)  # HxWx3
    per_pixel = absdiff.mean(axis=-1)  # HxW, 0..255
    amplified = np.clip(per_pixel * DIFF_AMPLIFY, 0, 255)
    heat = heat_colormap(amplified)
    alpha = np.full(heat.shape[:2] + (1,), 255, dtype=np.uint8)
    rgba = np.concatenate([heat, alpha], axis=-1)
    return Image.fromarray(rgba, mode="RGBA"), per_pixel


def mean_p95_max(arr: np.ndarray) -> dict:
    flat = arr.reshape(-1)
    if flat.size == 0:
        return {"mean": 0.0, "p95": 0.0, "max": 0.0}
    return {
        "mean": float(flat.mean()),
        "p95": float(np.percentile(flat, 95)),
        "max": float(flat.max()),
    }


def verdict(mean: float, pass_thr: float, flag_thr: float) -> str:
    if mean <= pass_thr:
        return "PASS"
    if mean <= flag_thr:
        return "NEAR"
    return "FLAG"


def draw_title_bar(canvas: Image.Image, text: str, height: int = 28) -> Image.Image:
    _, med = _fonts()
    bar = Image.new("RGBA", (canvas.width, height), (20, 20, 24, 255))
    d = ImageDraw.Draw(bar)
    d.text((8, height // 2), text, fill=(240, 240, 240, 255), font=med, anchor="lm")
    out = Image.new("RGBA", (canvas.width, canvas.height + height), (20, 20, 24, 255))
    out.paste(bar, (0, 0))
    out.paste(canvas, (0, height))
    return out


def hconcat(images: list[Image.Image], gap: int = 4, bg=(20, 20, 24, 255)) -> Image.Image:
    h = max(im.height for im in images)
    w = sum(im.width for im in images) + gap * (len(images) - 1)
    out = Image.new("RGBA", (w, h), bg)
    x = 0
    for im in images:
        out.paste(im, (x, 0), im if im.mode == "RGBA" else None)
        x += im.width + gap
    return out


def vconcat(images: list[Image.Image], gap: int = 4, bg=(20, 20, 24, 255)) -> Image.Image:
    w = max(im.width for im in images)
    h = sum(im.height for im in images) + gap * (len(images) - 1)
    out = Image.new("RGBA", (w, h), bg)
    y = 0
    for im in images:
        out.paste(im, (0, y), im if im.mode == "RGBA" else None)
        y += im.height + gap
    return out


def scale_to_width(im: Image.Image, target_w: int) -> Image.Image:
    if im.width == target_w:
        return im
    ratio = target_w / im.width
    target_h = max(1, round(im.height * ratio))
    return im.resize((target_w, target_h), Image.LANCZOS)


# ── region rect derivation ───────────────────────────────────────────────────

def rect_of(d) -> "tuple[int,int,int,int] | None":
    if not d:
        return None
    return (int(d["x"]), int(d["y"]), int(d["w"]), int(d["h"]))


def find_letter(letters: list, row: int, col: int, right: bool = False):
    for l in letters or []:
        if l.get("row") == row and l.get("col") == col and bool(l.get("right")) == right:
            return l
    for l in letters or []:
        if l.get("row") == row and l.get("col") == col:
            return l
    return None


def derive_regions(ref_json: dict) -> dict:
    """Returns {region_name: (x,y,w,h)} in design units, unpadded, from the ref JSON."""
    regions: dict[str, tuple] = {}

    letters = ref_json.get("letters") or []
    lL = find_letter(letters, 2, 3)
    lR = find_letter(letters, 2, 6)
    lQ = find_letter(letters, 1, 0)
    lP = find_letter(letters, 1, 9)
    for name, l in (("letterL", lL), ("letterR", lR), ("q", lQ), ("p", lP)):
        r = rect_of(l["rect"]) if l else None
        if r:
            regions[name] = r

    for name in ("bksp", "enter", "space", "capsTab", "chin", "bezel", "pressedF", "popup", "pressedSpace"):
        r = rect_of(ref_json.get(name))
        if r:
            regions[name] = r

    frets = ref_json.get("frets") or []
    if frets:
        f0 = rect_of(frets[0])
        if f0:
            fx, fy, fw, fh = f0
            regions["fret1"] = (fx, fy - 6, fw, fh + 12)

    ribbon = rect_of(ref_json.get("ribbon"))
    if ribbon:
        rx, ry, _, _ = ribbon
        regions["ribbon"] = (rx, ry, 300, 60)
    else:
        regions["ribbon"] = (0, 0, 300, 60)

    # H2: the old (40,ribbon-bottom,160,120) patch landed on the reference's shift
    # icon in the function strip and flagged ~31 on every board regardless of the
    # native renderer's own correctness. Land it on genuine case-background pixels
    # instead: the band between the ribbon bottom (suggH) and the function-strip
    # top (funcY) — x 40..200 — which is empty case, not UI chrome.
    fstrip = rect_of(ref_json.get("fstrip"))
    suggh_bottom = ribbon[1] + ribbon[3] if ribbon else None
    funcy_top = fstrip[0 + 1] if fstrip else None  # fstrip=(x,y,w,h) -> y
    deck_y = suggh_bottom if suggh_bottom is not None else 60
    deck_h = (funcy_top - deck_y) if (funcy_top is not None and funcy_top > deck_y) else 34
    regions["deck"] = (40, deck_y, 160, max(8, deck_h))

    # Second deck patch on the bezel band (case background between the key edge
    # and the board edge), per H2.
    bezel = rect_of(ref_json.get("bezel"))
    if bezel:
        bx, by, bw, bh = bezel
        regions["deck2"] = (40, by, 160, bh)

    return regions


def pad_rect(rect: tuple, pad: int, bounds: tuple[int, int]) -> tuple[int, int, int, int]:
    x, y, w, h = rect
    W, H = bounds
    x0 = max(0, x - pad)
    y0 = max(0, y - pad)
    x1 = min(W, x + w + pad)
    y1 = min(H, y + h + pad)
    x1 = max(x1, x0 + 1)
    y1 = max(y1, y0 + 1)
    return (x0, y0, x1 - x0, y1 - y0)


# ── per-stem processing ──────────────────────────────────────────────────────

def load_pair(root: Path, stem: str, native_dir: Path | None = None):
    nat_dir = native_dir if native_dir is not None else (root / "native")
    ref_png = root / "ref" / f"{stem}.png"
    ref_json_p = root / "ref" / f"{stem}.json"
    nat_png = nat_dir / f"{stem}.png"
    nat_json_p = nat_dir / f"{stem}.json"
    if not (ref_png.exists() and nat_png.exists()):
        return None
    ref_im = load_rgba(ref_png)
    nat_im = load_rgba(nat_png)
    ref_json = json.loads(ref_json_p.read_text()) if ref_json_p.exists() else {}
    nat_json = json.loads(nat_json_p.read_text()) if nat_json_p.exists() else {}

    height_flag = False
    if ref_im.height != nat_im.height:
        height_flag = True
        target_h = max(ref_im.height, nat_im.height)
        ref_im = pad_to_height(ref_im, target_h)
        nat_im = pad_to_height(nat_im, target_h)

    if ref_im.width != DESIGN_W or nat_im.width != DESIGN_W:
        # Best-effort: don't crash the whole batch over an off-width render;
        # note it and continue (region rects assume DESIGN_W==1637).
        pass

    return {
        "ref_im": ref_im,
        "nat_im": nat_im,
        "ref_json": ref_json,
        "nat_json": nat_json,
        "height_flag": height_flag,
    }


def crop_region(im: Image.Image, rect: tuple[int, int, int, int]) -> Image.Image:
    x, y, w, h = rect
    box = (x, y, x + w, y + h)
    return im.crop(box)


def legend_mask(shape: tuple[int, int]) -> np.ndarray:
    """Boolean HxW mask, True where masked OUT (i.e. excluded from the
    legend-masked score) — the central LEGEND_MASK_FRAC x LEGEND_MASK_FRAC box."""
    h, w = shape
    mh, mw = int(h * LEGEND_MASK_FRAC), int(w * LEGEND_MASK_FRAC)
    y0 = (h - mh) // 2
    x0 = (w - mw) // 2
    mask = np.zeros((h, w), dtype=bool)
    mask[y0:y0 + mh, x0:x0 + mw] = True
    return mask


def legend_box_stats(per_pixel: np.ndarray) -> dict:
    """Round 5/B: the 'legend' sub-score — mean/p95/max over the SAME central
    LEGEND_MASK_FRAC x LEGEND_MASK_FRAC box that 'legend-masked' excludes, i.e.
    the box where the glyph itself sits. Meaningful now that scripts/
    skin_parity_ref.mjs injects real Roboto @font-face rules so the reference
    renders the same family the native painters use — before that fix this
    score was dominated by cross-platform font substitution (DejaVu/Liberation
    vs Roboto) rather than any real KeycapPainter mismatch, which is why it
    was masked out entirely up to Round 4. Reported ALONGSIDE legend-masked,
    never replacing it: legend-masked still isolates cap SHAPE/shading."""
    if not per_pixel.size:
        return {"mean": 0.0, "p95": 0.0, "max": 0.0}
    mask = legend_mask(per_pixel.shape)
    inside = per_pixel[mask]
    return mean_p95_max(inside) if inside.size else {"mean": 0.0, "p95": 0.0, "max": 0.0}


def build_full_sheet(stem: str, ref_im: Image.Image, nat_im: Image.Image, global_score: dict) -> Image.Image:
    diff_im, _ = diff_image(ref_im, nat_im)
    ref_s = scale_to_width(ref_im, SHEET_DOWNSCALE_W)
    nat_s = scale_to_width(nat_im, SHEET_DOWNSCALE_W)
    diff_s = scale_to_width(diff_im, SHEET_DOWNSCALE_W)
    row = hconcat([ref_s, nat_s, diff_s], gap=6)
    title = f"{stem}   global mean-abs-diff={global_score['mean']:.2f}  p95={global_score['p95']:.2f}  max={global_score['max']:.2f}"
    return draw_title_bar(row, title)


def build_regions_sheet(stem: str, regions_data: list[dict]) -> Image.Image:
    small, _ = _fonts()
    rows = []
    for rd in regions_data:
        ref_c = rd["ref_crop"]
        nat_c = rd["nat_crop"]
        diff_c = rd["diff_crop"]

        def up(im):
            return im.resize((im.width * REGION_UPSCALE, im.height * REGION_UPSCALE), Image.NEAREST)

        trio = hconcat([up(ref_c), up(nat_c), up(diff_c)], gap=4)
        label = f"{rd['name']}  mean={rd['mean']:.2f} p95={rd['p95']:.2f} max={rd['max']:.2f}"
        if rd.get("masked") is not None:
            label += f"  | legend-masked mean={rd['masked']['mean']:.2f}"
        if rd.get("legend") is not None:
            label += f"  | legend mean={rd['legend']['mean']:.2f}"
        label += f"  [{rd['verdict']}]"
        label_h = 20
        labeled = Image.new("RGBA", (trio.width, trio.height + label_h), (30, 30, 34, 255))
        d = ImageDraw.Draw(labeled)
        d.text((6, 3), label, fill=(230, 230, 230, 255), font=small)
        labeled.paste(trio, (0, label_h), trio)
        rows.append(labeled)
    sheet = vconcat(rows, gap=6, bg=(15, 15, 18, 255))
    return draw_title_bar(sheet, f"{stem} — per-region comparison")


def process_stem(root: Path, stem: str, pass_thr: float, flag_thr: float, out_dir: Path, native_dir: Path | None = None):
    pair = load_pair(root, stem, native_dir)
    if pair is None:
        return None
    ref_im, nat_im = pair["ref_im"], pair["nat_im"]
    ref_json = pair["ref_json"]

    global_diff_im, global_per_pixel = diff_image(ref_im, nat_im)
    global_stats = mean_p95_max(global_per_pixel)
    global_stats["verdict"] = verdict(global_stats["mean"], pass_thr, flag_thr)
    if pair["height_flag"]:
        global_stats["height_mismatch"] = True

    full_sheet = build_full_sheet(stem, ref_im, nat_im, global_stats)
    full_sheet.convert("RGB").save(out_dir / f"{stem}.png")

    bounds = (ref_im.width, ref_im.height)
    raw_regions = derive_regions(ref_json)

    regions_data = []
    region_report = {}
    for name in REGION_ORDER:
        if name not in raw_regions:
            continue
        rect = pad_rect(raw_regions[name], PAD, bounds)
        ref_crop = crop_region(ref_im, rect)
        nat_crop = crop_region(nat_im, rect)
        if ref_crop.size != nat_crop.size:
            # Shouldn't happen (both padded to same bounds) but guard anyway.
            w = min(ref_crop.width, nat_crop.width)
            h = min(ref_crop.height, nat_crop.height)
            ref_crop = ref_crop.crop((0, 0, w, h))
            nat_crop = nat_crop.crop((0, 0, w, h))
        diff_crop, per_pixel = diff_image(ref_crop, nat_crop)
        stats = mean_p95_max(per_pixel)
        stats["verdict"] = verdict(stats["mean"], pass_thr, flag_thr)

        masked_stats = None
        legend_stats = None
        if name in KEY_REGIONS and per_pixel.size:
            mask = legend_mask(per_pixel.shape)
            outside = per_pixel[~mask]
            masked_stats = mean_p95_max(outside) if outside.size else {"mean": 0.0, "p95": 0.0, "max": 0.0}
            masked_stats["verdict"] = verdict(masked_stats["mean"], pass_thr, flag_thr)
            # Round 5/B: the un-masked counterpart, now that the reference
            # renders real Roboto (see scripts/skin_parity_ref.mjs) — scores
            # the glyph itself instead of masking it out.
            legend_stats = legend_box_stats(per_pixel)
            legend_stats["verdict"] = verdict(legend_stats["mean"], pass_thr, flag_thr)

        regions_data.append({
            "name": name,
            "ref_crop": ref_crop,
            "nat_crop": nat_crop,
            "diff_crop": diff_crop,
            "rect": rect,
            **stats,
            "masked": masked_stats,
            "legend": legend_stats,
        })
        region_report[name] = {k: v for k, v in stats.items()}
        if masked_stats is not None:
            region_report[name]["legend_masked"] = masked_stats
        if legend_stats is not None:
            region_report[name]["legend"] = legend_stats

    regions_sheet = build_regions_sheet(stem, regions_data)
    regions_sheet.convert("RGB").save(out_dir / f"{stem}_regions.png")

    worst_region = None
    worst_mean = -1.0
    for name, r in region_report.items():
        if r["mean"] > worst_mean:
            worst_mean = r["mean"]
            worst_region = name

    # item3-k: "zero FLAG regions at threshold 14.0" let a stem with a dozen
    # regions scoring 10-13 (real, visible residuals — NEAR, not PASS) call
    # itself clean. Tally every region AND its legend/legend_masked sub-score
    # (dotted names, e.g. "bksp.legend") that misses the PASS threshold, so
    # the acceptance bar downstream (see run()'s own doc) is "zero regions
    # above PASS, or an explicit exception" — not "zero regions above FLAG".
    near_regions: list[str] = []
    flag_regions: list[str] = []
    excepted_regions: list[str] = []
    for name, r in region_report.items():
        for sub_name, sub in ((name, r), (f"{name}.legend_masked", r.get("legend_masked")), (f"{name}.legend", r.get("legend"))):
            if sub is None:
                continue
            v = sub.get("verdict") if isinstance(sub, dict) else None
            if v == "NEAR":
                near_regions.append(sub_name)
            elif v == "FLAG":
                # EXCEPTIONS: a documented, ceiling-bounded FLAG (see that
                # dict's own doc) doesn't count against the acceptance bar —
                # but only up to the ceiling measured when it was written, so
                # a regression past that point still fails the run like any
                # other FLAG.
                ceiling = EXCEPTIONS.get((stem, sub_name))
                if ceiling is not None and sub.get("mean", float("inf")) <= ceiling:
                    excepted_regions.append(sub_name)
                else:
                    flag_regions.append(sub_name)

    return {
        "stem": stem,
        "global": global_stats,
        "regions": region_report,
        "worst_region": worst_region,
        "worst_mean": worst_mean,
        "near_regions": near_regions,
        "flag_regions": flag_regions,
        "excepted_regions": excepted_regions,
    }


def build_index(root: Path, out_dir: Path, per_stem: list[dict], native_dir: Path | None = None):
    nat_dir = native_dir if native_dir is not None else (root / "native")
    tiles = []
    for entry in per_stem:
        stem = entry["stem"]
        nat_png = nat_dir / f"{stem}.png"
        if not nat_png.exists():
            continue
        im = load_rgba(nat_png)
        tile = scale_to_width(im, max(1, im.width // 4))
        small, _ = _fonts()
        label_h = 18
        labeled = Image.new("RGBA", (tile.width, tile.height + label_h), (25, 25, 28, 255))
        d = ImageDraw.Draw(labeled)
        d.text((4, 2), f"{stem}  {entry['global']['mean']:.1f}", fill=(230, 230, 230, 255), font=small)
        labeled.paste(tile, (0, label_h), tile)
        tiles.append(labeled)

    if tiles:
        cols = 5
        rows_imgs = []
        for i in range(0, len(tiles), cols):
            rows_imgs.append(hconcat(tiles[i:i + cols], gap=4, bg=(10, 10, 12, 255)))
        contact = vconcat(rows_imgs, gap=4, bg=(10, 10, 12, 255))
        contact = draw_title_bar(contact, f"Skin parity — {len(tiles)} boards")
        contact.convert("RGB").save(out_dir / "INDEX.png")
    else:
        blank = Image.new("RGB", (400, 60), (30, 30, 30))
        d = ImageDraw.Draw(blank)
        d.text((8, 20), "no stems rendered", fill=(220, 220, 220))
        blank.save(out_dir / "INDEX.png")

    ranked = sorted(per_stem, key=lambda e: -e["worst_mean"])
    lines = ["# Skin parity — INDEX", "", "Sorted by worst region (highest mean-abs-diff first).", ""]
    lines.append("| stem | global mean | worst region | worst mean | verdict |")
    lines.append("|---|---|---|---|---|")
    for e in ranked:
        lines.append(
            f"| {e['stem']} | {e['global']['mean']:.2f} | {e['worst_region']} | "
            f"{e['worst_mean']:.2f} | {e['global']['verdict']} |"
        )
    (out_dir / "INDEX.md").write_text("\n".join(lines) + "\n")


# ── main ─────────────────────────────────────────────────────────────────────

def discover_stems(root: Path, native_dir: Path | None = None) -> list[str]:
    ref_dir = root / "ref"
    nat_dir = native_dir if native_dir is not None else (root / "native")
    if not ref_dir.is_dir() or not nat_dir.is_dir():
        return []
    ref_stems = {p.stem for p in ref_dir.glob("*.png")}
    nat_stems = {p.stem for p in nat_dir.glob("*.png")}
    return sorted(ref_stems & nat_stems)


def run(root: Path, only: "list[str] | None", pass_thr: float, flag_thr: float, native_dir: Path | None = None) -> int:
    # H4: --native-dir points a comparison run at a different native-side render
    # (e.g. NativeKeyboardViewRenderTest's full-view PNG) than the painter-only
    # SkinParityRenderTest harness's own native/ directory. Route its outputs to
    # sibling compare_view/ + report_view.json so they never clobber the main
    # native/ run's compare/ + report.json for a stem both sides happen to share
    # (soft_black_silver is exactly such a stem).
    using_alt_native = native_dir is not None
    compare_dir = root / ("compare_view" if using_alt_native else "compare")
    compare_dir.mkdir(parents=True, exist_ok=True)
    report_path = root / ("report_view.json" if using_alt_native else "report.json")

    stems = discover_stems(root, native_dir)
    if only:
        wanted = set(only)
        stems = [s for s in stems if s in wanted]
        missing = wanted - set(stems)
        for m in missing:
            print(f"warning: requested stem '{m}' not found on both sides", file=sys.stderr)

    nat_label = str(native_dir) if using_alt_native else f"{root}/native"
    if not stems:
        print(f"no matching stems found under {root}/ref and {nat_label}", file=sys.stderr)
        report = {"root": str(root), "pass_threshold": pass_thr, "flag_threshold": flag_thr, "stems": {}}
        report_path.write_text(json.dumps(report, indent=2))
        return 1

    per_stem_results = []
    for stem in stems:
        print(f"processing {stem} ...")
        result = process_stem(root, stem, pass_thr, flag_thr, compare_dir, native_dir)
        if result is None:
            continue
        per_stem_results.append(result)
        # item3-k: print the NEAR/FLAG region TALLY per stem, not a blended
        # global mean — a stem can average PASS while still carrying a real,
        # visible per-region residual a global number would hide (see this
        # function's own doc for the exact "10-13 mean, 20/26 boards" case
        # that motivated this).
        print(f"  global mean={result['global']['mean']:.2f} verdict={result['global']['verdict']} "
              f"worst_region={result['worst_region']} ({result['worst_mean']:.2f}) "
              f"near={len(result['near_regions'])} flag={len(result['flag_regions'])}")
        if result["flag_regions"]:
            print(f"    FLAG: {', '.join(result['flag_regions'])}")
        if result["near_regions"]:
            print(f"    NEAR: {', '.join(result['near_regions'])}")
        if result["excepted_regions"]:
            print(f"    EXCEPTED (see EXCEPTIONS): {', '.join(result['excepted_regions'])}")

    build_index(root, compare_dir, per_stem_results, native_dir)

    global_mean_all = (
        sum(r["global"]["mean"] for r in per_stem_results) / len(per_stem_results)
        if per_stem_results else 0.0
    )
    total_near = sum(len(r["near_regions"]) for r in per_stem_results)
    total_flag = sum(len(r["flag_regions"]) for r in per_stem_results)
    total_excepted = sum(len(r["excepted_regions"]) for r in per_stem_results)
    report = {
        "root": str(root),
        "native_dir": nat_label,
        "pass_threshold": pass_thr,
        "flag_threshold": flag_thr,
        "global_mean": global_mean_all,
        # item3-k: the acceptance bar is "zero regions above pass_threshold
        # (6.0), or an explicit, justified exception list" — NOT "zero
        # regions above flag_threshold". These two counts are what that bar
        # actually checks; global_mean above is kept only for trend-watching,
        # never as the pass/fail signal. total_excepted_regions is neither —
        # it's a documented, ceiling-bounded carve-out (see the EXCEPTIONS
        # dict's own doc) that does NOT count toward total_flag_regions or
        # the exit code, but is still reported here so it stays visible
        # rather than silently vanishing into a PASS.
        "total_near_regions": total_near,
        "total_flag_regions": total_flag,
        "total_excepted_regions": total_excepted,
        "stems": {
            r["stem"]: {
                "global": r["global"],
                "regions": r["regions"],
                "worst_region": r["worst_region"],
                "worst_mean": r["worst_mean"],
                "near_regions": r["near_regions"],
                "flag_regions": r["flag_regions"],
                "excepted_regions": r["excepted_regions"],
            }
            for r in per_stem_results
        },
    }
    report_path.write_text(json.dumps(report, indent=2))
    print(f"\nwrote {report_path}")
    print(f"wrote {compare_dir / 'INDEX.png'} and INDEX.md")

    # item3-k acceptance bar: zero regions above pass_threshold, full stop —
    # a stem whose GLOBAL mean is PASS can still carry FLAG/NEAR regions (see
    # this file's own note on the old "flagged stems" line only checking the
    # blended global verdict, which is exactly the gap that let 20/26 boards'
    # bksp region sit at 9-11 unnoticed). List every stem carrying a FLAG or
    # NEAR region explicitly, per the task's own verify step.
    flag_stems = sorted({r["stem"] for r in per_stem_results if r["flag_regions"]})
    near_stems = sorted({r["stem"] for r in per_stem_results if r["near_regions"]})
    print(f"\ntotal FLAG regions: {total_flag}  (stems: {len(flag_stems)})")
    if flag_stems:
        print(f"  FLAG stems: {', '.join(flag_stems)}")
    print(f"total NEAR regions: {total_near}  (stems: {len(near_stems)})")
    if near_stems:
        print(f"  NEAR stems: {', '.join(near_stems)}")
    if total_excepted:
        excepted_stems = sorted({r["stem"] for r in per_stem_results if r["excepted_regions"]})
        print(f"total EXCEPTED regions: {total_excepted}  (stems: {len(excepted_stems)}) — see EXCEPTIONS in this file")
        print(f"  EXCEPTED stems: {', '.join(excepted_stems)}")
    return 1 if total_flag else 0


# ── self-test ────────────────────────────────────────────────────────────────

def _make_synthetic(tmp: Path):
    (tmp / "ref").mkdir(parents=True, exist_ok=True)
    (tmp / "native").mkdir(parents=True, exist_ok=True)

    W, H = 1637, 900
    rng = np.random.default_rng(42)

    def base_board():
        arr = np.full((H, W, 4), 255, dtype=np.uint8)
        arr[..., 0] = 40
        arr[..., 1] = 42
        arr[..., 2] = 48
        return arr

    ref_arr = base_board()
    nat_arr = ref_arr.copy()

    letters = []
    key_w, key_h = 140, 100
    row_ys = {1: 120, 2: 230, 3: 340}
    for row, y in row_ys.items():
        for col in range(10):
            x = 20 + col * (key_w + 10)
            ref_arr[y:y + key_h, x:x + key_w] = (200, 200, 205, 255)
            nat_arr[y:y + key_h, x:x + key_w] = (198, 199, 204, 255)
            if row == 2 and col == 3:
                nat_arr[y + 30:y + 70, x + 30:x + 70] = (0, 0, 0, 255)
                ref_arr[y + 30:y + 70, x + 30:x + 70] = (0, 0, 0, 255)
            letters.append({
                "row": row, "col": col, "ch": chr(ord('A') + col),
                "right": False,
                "rect": {"x": x, "y": y, "w": key_w, "h": key_h},
            })

    bksp = {"x": 1560, "y": 120, "w": 60, "h": 100}
    enter = {"x": 1560, "y": 230, "w": 60, "h": 100}
    space = {"x": 400, "y": 450, "w": 800, "h": 90}
    for r, col in ((bksp, (150, 60, 60)), (enter, (60, 150, 60)), (space, (170, 170, 175))):
        x, y, w, h = r["x"], r["y"], r["w"], r["h"]
        ref_arr[y:y + h, x:x + w] = (*col, 255)
        nat_arr[y:y + h, x:x + w] = (col[0] + 5, col[1], col[2], 255)

    fret1 = {"x": 20, "y": 560, "w": 1600, "h": 28}
    ref_arr[560:588, 20:1620] = (100, 100, 110, 255)
    nat_arr[560:588, 20:1620] = (100, 100, 110, 255)
    # Inject a real difference in a chunk of fret1 so it shows up as FLAG.
    nat_arr[560:588, 400:900] = (250, 30, 30, 255)

    caps_tab = {"x": 20, "y": 680, "w": 90, "h": 60}
    ref_arr[680:740, 20:110] = (80, 80, 90, 255)
    nat_arr[680:740, 20:110] = (80, 80, 90, 255)

    chin = {"x": 0, "y": 820, "w": 1637, "h": 64}
    ref_arr[820:884, :] = (30, 30, 34, 255)
    nat_arr[820:884, :] = (32, 32, 36, 255)

    bezel = {"x": 0, "y": 0, "w": 1637, "h": H}
    ribbon = {"x": 0, "y": 0, "w": 300, "h": 60}
    ref_arr[0:60, 0:300] = (60, 60, 70, 255)
    nat_arr[0:60, 0:300] = (60, 60, 70, 255)

    fstrip = {"x": 0, "y": 60, "w": 1637, "h": 40}

    ref_json = {
        "stem": "selftest_stem", "combo": {}, "kbh": H,
        "letters": letters, "bksp": bksp, "enter": enter, "space": space,
        "frets": [fret1], "capsTab": caps_tab, "chin": chin, "bezel": bezel,
        "fstrip": fstrip, "ribbon": ribbon, "casebg": {"x": 0, "y": 0, "w": 1637, "h": H},
    }
    nat_json = dict(ref_json)

    Image.fromarray(ref_arr, "RGBA").save(tmp / "ref" / "selftest_stem.png")
    Image.fromarray(nat_arr, "RGBA").save(tmp / "native" / "selftest_stem.png")
    (tmp / "ref" / "selftest_stem.json").write_text(json.dumps(ref_json))
    (tmp / "native" / "selftest_stem.json").write_text(json.dumps(nat_json))

    # Second stem with a mismatched height, to exercise the magenta-pad path.
    ref2 = ref_arr.copy()
    nat2 = nat_arr[: H - 50].copy()
    Image.fromarray(ref2, "RGBA").save(tmp / "ref" / "selftest_short.png")
    Image.fromarray(nat2, "RGBA").save(tmp / "native" / "selftest_short.png")
    ref_json2 = dict(ref_json)
    ref_json2["stem"] = "selftest_short"
    (tmp / "ref" / "selftest_short.json").write_text(json.dumps(ref_json2))
    (tmp / "native" / "selftest_short.json").write_text(json.dumps(ref_json2))


def selftest() -> int:
    scratch_root = Path(
        "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad"
    )
    tmp_parent = scratch_root if scratch_root.is_dir() else None
    tmpdir = Path(tempfile.mkdtemp(prefix="skin_parity_selftest_", dir=tmp_parent))
    try:
        _make_synthetic(tmpdir)
        rc = run(tmpdir, None, pass_thr=6, flag_thr=14)
        report = json.loads((tmpdir / "report.json").read_text())

        assert "selftest_stem" in report["stems"], "selftest_stem missing from report"
        assert "selftest_short" in report["stems"], "selftest_short missing from report"
        stem_report = report["stems"]["selftest_stem"]
        assert "fret1" in stem_report["regions"], "fret1 region missing"
        assert stem_report["regions"]["fret1"]["mean"] > 14, (
            f"expected fret1 to FLAG (injected diff), got mean={stem_report['regions']['fret1']['mean']}"
        )
        assert stem_report["regions"]["fret1"]["verdict"] == "FLAG"
        assert "legend_masked" in stem_report["regions"]["letterL"], "letterL missing legend_masked score"

        short_report = report["stems"]["selftest_short"]
        assert short_report["global"].get("height_mismatch") is True, "height mismatch not flagged"

        for name in ("selftest_stem.png", "selftest_stem_regions.png",
                     "selftest_short.png", "selftest_short_regions.png",
                     "INDEX.png", "INDEX.md"):
            p = tmpdir / "compare" / name
            assert p.exists(), f"missing output {p}"

        print("\nSELFTEST OK")
        print(f"(synthetic outputs were written to {tmpdir}, not the tracked tree)")
        return 0 if rc in (0, 1) else rc
    except AssertionError as e:
        print(f"\nSELFTEST FAILED: {e}", file=sys.stderr)
        return 1
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument(
        "--root",
        default="/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity",
        help="directory containing ref/ and native/ subdirs (default matches "
             "scripts/skin_parity_ref.mjs's OUT_DIR, since build/skin-parity is "
             "NOT git-ignored at the repo root)",
    )
    ap.add_argument("--only", default=None, help="comma-separated list of stems to process")
    ap.add_argument("--pass", dest="pass_thr", type=float, default=6.0)
    ap.add_argument("--flag", dest="flag_thr", type=float, default=14.0)
    ap.add_argument(
        "--native-dir", dest="native_dir", default=None,
        help="H4: compare ref/<stem>.png against <native-dir>/<stem>.png instead of "
             "<root>/native/<stem>.png — e.g. NativeKeyboardViewRenderTest's full-view "
             "PNG directory, so the integration render (with function-strip icons and "
             "ribbon text, which SkinParityRenderTest's painter-only harness never "
             "draws) can be scored against the same ref/ boards. Writes to "
             "<root>/compare_view/ + <root>/report_view.json instead of the main "
             "compare/ + report.json so it never clobbers the painter-harness run.",
    )
    ap.add_argument("--selftest", action="store_true", help="run the synthetic self-test and exit")
    args = ap.parse_args()

    if args.selftest:
        sys.exit(selftest())

    root = Path(args.root)
    only = [s.strip() for s in args.only.split(",")] if args.only else None
    native_dir = Path(args.native_dir) if args.native_dir else None
    sys.exit(run(root, only, args.pass_thr, args.flag_thr, native_dir))


if __name__ == "__main__":
    main()
