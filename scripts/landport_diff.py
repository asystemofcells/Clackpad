#!/usr/bin/env python3
"""landport_diff.py — item3-k: scripts/landport_ref.mjs +
NativeLandscapeKeyboardViewRenderTest.kt used to emit only side-by-side PNGs
(and a `_manifest.json` of region RECTS nobody actually diffed against) — no
numeric score, exactly the same gap scripts/skin_parity_diff.py already
closed for the portrait harness. This is that same numeric layer for
landport: per-stem WHOLE-BOARD score plus per-REGION scores (tpad/strip/
modetog/ctrl/clickbox/center/letter/space) derived from the rects
`landport_ref.mjs` already computes in design units (0..3200 x 0..390) and
already writes into `landport/ref/_manifest.json` — this script just never
existed to read them.

GEOMETRY NOTE: both sides render at the SAME `scale = boardWidthPx / 3200`
(landport_ref.mjs's 1600px viewport and NativeLandscapeKeyboardViewRenderTest's
BOARD_WIDTH_PX are both 1600 — see that test's own class doc), so ref and
native PNGs are pixel-identical in size and rect coordinates need no
per-side re-derivation the way skin_parity_diff.py's ref-only JSON does.

Reuses skin_parity_diff.py's own diff_image/mean_p95_max/verdict/hconcat/
draw_title_bar/scale_to_width so the diff math and PASS/NEAR/FLAG thresholds
stay identical (and in sync with any future change) across every harness in
this repo.

Inputs expected under --root (default matches the two harnesses' own OUT_DIRs):
  landport/ref/_manifest.json + landport/ref/<stem>.png
  landport/native/<stem>.png

Outputs:
  <root>/landport-diff/<stem>.png   [ref | native | diff] whole-board sheet
  <root>/landport-diff/<stem>_regions.png  per-region comparison sheet
  <root>/landport-diff/report.json  per-stem, per-region mean/p95/max + verdict

Usage:
  python3 scripts/landport_diff.py [--root DIR] [--pass 6] [--flag 14]
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from skin_parity_diff import (  # noqa: E402
    diff_image, draw_title_bar, hconcat, load_rgba, mean_p95_max, scale_to_width, vconcat, verdict,
)

DEFAULT_ROOT = "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity"
REGION_NAMES = ["tpad", "strip", "modetog", "ctrl", "clickbox", "center", "letter", "space"]

# CLACKPAD DEVIATIONS (see LandportGeometry.kt's "CLACKPAD DEVIATION" notes, pinned by
# LandportGeometryTest): the native board adds a shift chip that keyboard.html's DOM does not have
# and re-flows the modifier cluster to fit it. The reference rects in _manifest.json are the DOM's,
# so for these regions the two sides crop DIFFERENT content by design — they are still scored and
# printed, but with the verdict "DEVIATES" and never counted as NEAR/FLAG.
#   console: the right column became two rows (shift|ctrl|alt over mode toggle + click pads) and
#     widened (RCW 0.27->0.348 of the console, paid for by the middle column), so the strip starts at a
#     different x and is narrower.
#   round 20 / item C ("buttons overlap the silver trims"): every console control now stands in the content
#     band BETWEEN the console frame's top and bottom frets, 5-8 du clear of each (keyboard.html's controls
#     span the whole panel and run under the frets), so the pad is 324 du at the neutral key height (354 in
#     the DOM) and every control is shorter and starts lower — see LandportLayout.consoleClear. In the
#     linear layout the three columns stop 14 du above the bezel (they stood on it), which also moves the
#     mode toggle and the click box: "modetog" and "clickbox" join the deviating regions there.
#   linear: the left column widened 300->450 (so tpad/strip/every key column moved) for the third chip.
# The user's Trackpad Row buttons (LandportQuickRow) are a further addition keyboard.html's landscape has
# no counterpart for: a strip of icon buttons under the suggestion words, which also makes the strip
# shorter. In the console that puts new content inside the "center" panel too (its strip is already
# listed); in the linear layout the suggestion column is 100 du wider (490, not 390) while the
# buttons are shown, every key 10 du narrower — "strip", "letter" and "space" are already listed there.
DEVIATES_BY_DESIGN = {
    "console": {"tpad", "strip", "ctrl", "modetog", "clickbox", "center"},
    "linear": {"tpad", "strip", "ctrl", "modetog", "clickbox", "letter", "space"},
}
PAD = 4  # design-unit padding around each cropped region (landport's own unit == 1px at scale 0.5 x 3200)


def rect_to_px(rect: dict, scale: float, bounds: tuple[int, int]) -> tuple[int, int, int, int]:
    """rect is {x,y,w,h} in landport's 3200x390 design units; scale is boardWidthPx/3200."""
    x = max(0, round((rect["x"] - PAD) * scale))
    y = max(0, round((rect["y"] - PAD) * scale))
    x2 = min(bounds[0], round((rect["x"] + rect["w"] + PAD) * scale))
    y2 = min(bounds[1], round((rect["y"] + rect["h"] + PAD) * scale))
    return (x, y, max(x + 1, x2), max(y + 1, y2))


def load_manifest(root: Path) -> dict:
    path = root / "landport" / "ref" / "_manifest.json"
    entries = json.loads(path.read_text())
    return {e["name"]: e for e in entries if e.get("ok")}


def deviating_regions(stem: str) -> set:
    """Regions of [stem]'s layout (console_*/linear_*) that differ from keyboard.html by design."""
    layout = "linear" if stem.startswith("linear_") else "console"
    return DEVIATES_BY_DESIGN[layout]


def process_stem(root: Path, stem: str, rects: dict, pass_thr: float, flag_thr: float, out_dir: Path):
    ref_path = root / "landport" / "ref" / f"{stem}.png"
    nat_path = root / "landport" / "native" / f"{stem}.png"
    if not ref_path.exists() or not nat_path.exists():
        print(f"  ! {stem}: missing on {'native' if ref_path.exists() else 'ref'} side", file=sys.stderr)
        return None

    ref_im = load_rgba(ref_path)
    nat_im = load_rgba(nat_path)
    if ref_im.size != nat_im.size:
        # Shouldn't happen at a shared scale (see module doc) — crop to the
        # overlap rather than crash, same fallback skin_parity_diff.py uses.
        w = min(ref_im.width, nat_im.width)
        h = min(ref_im.height, nat_im.height)
        ref_im = ref_im.crop((0, 0, w, h))
        nat_im = nat_im.crop((0, 0, w, h))

    global_diff, global_pp = diff_image(ref_im, nat_im)
    global_stats = mean_p95_max(global_pp)
    global_stats["verdict"] = verdict(global_stats["mean"], pass_thr, flag_thr)

    full_sheet = hconcat(
        [scale_to_width(ref_im, 700), scale_to_width(nat_im, 700), scale_to_width(global_diff, 700)], gap=6,
    )
    draw_title_bar(
        full_sheet, f"{stem}   global mean-abs-diff={global_stats['mean']:.2f}  p95={global_stats['p95']:.2f}",
    ).convert("RGB").save(out_dir / f"{stem}.png")

    cv_px = rects.get("cvPx") or {"w": ref_im.width, "h": ref_im.height}
    scale = cv_px["w"] / 3200.0
    bounds = (ref_im.width, ref_im.height)

    region_report = {}
    region_rows = []
    by_design = deviating_regions(stem)
    for name in REGION_NAMES:
        r = rects.get(name)
        if not r:
            continue
        box = rect_to_px(r, scale, bounds)
        if box[2] <= box[0] or box[3] <= box[1]:
            continue
        ref_c = ref_im.crop(box)
        nat_c = nat_im.crop(box)
        diff_c, pp = diff_image(ref_c, nat_c)
        stats = mean_p95_max(pp)
        stats["verdict"] = "DEVIATES" if name in by_design else verdict(stats["mean"], pass_thr, flag_thr)
        region_report[name] = stats

        def up(im, factor=3):
            return im.resize((im.width * factor, im.height * factor))
        trio = hconcat([up(ref_c), up(nat_c), up(diff_c)], gap=4)
        label = f"{name}  mean={stats['mean']:.2f} p95={stats['p95']:.2f}  [{stats['verdict']}]"
        labeled = Image_new_with_label(trio, label)
        region_rows.append(labeled)

    if region_rows:
        sheet = vconcat(region_rows, gap=6, bg=(15, 15, 18, 255))
        draw_title_bar(sheet, f"{stem} — per-region comparison").convert("RGB").save(out_dir / f"{stem}_regions.png")

    worst_region, worst_mean = None, -1.0
    for name, r in region_report.items():
        if r["verdict"] == "DEVIATES":
            continue
        if r["mean"] > worst_mean:
            worst_mean, worst_region = r["mean"], name
    near_regions = [n for n, r in region_report.items() if r["verdict"] == "NEAR"]
    flag_regions = [n for n, r in region_report.items() if r["verdict"] == "FLAG"]

    return {
        "stem": stem,
        "global": global_stats,
        "regions": region_report,
        "worst_region": worst_region,
        "worst_mean": worst_mean,
        "near_regions": near_regions,
        "flag_regions": flag_regions,
    }


def Image_new_with_label(im, label: str):
    # Local helper (kept out of skin_parity_diff's own private label-drawing
    # path — that one assumes the {mean,p95,max,masked,legend} shape this
    # script's simpler region stats don't carry) — same visual convention
    # (dark bar, light text) as skin_parity_diff.py's build_regions_sheet.
    from PIL import Image, ImageDraw
    from skin_parity_diff import _fonts
    small, _ = _fonts()
    label_h = 20
    labeled = Image.new("RGBA", (im.width, im.height + label_h), (30, 30, 34, 255))
    d = ImageDraw.Draw(labeled)
    d.text((6, 3), label, fill=(230, 230, 230, 255), font=small)
    labeled.paste(im, (0, label_h), im)
    return labeled


def run(root: Path, pass_thr: float, flag_thr: float) -> int:
    out_dir = root / "landport-diff"
    out_dir.mkdir(parents=True, exist_ok=True)
    manifest = load_manifest(root)
    if not manifest:
        print(f"no usable entries in {root / 'landport' / 'ref' / '_manifest.json'}", file=sys.stderr)
        return 1

    per_stem = []
    for stem, entry in manifest.items():
        result = process_stem(root, stem, entry["rects"], pass_thr, flag_thr, out_dir)
        if result is None:
            continue
        per_stem.append(result)
        print(f"  {stem}: global mean={result['global']['mean']:.2f} [{result['global']['verdict']}] "
              f"worst={result['worst_region']} ({result['worst_mean']:.2f}) "
              f"near={len(result['near_regions'])} flag={len(result['flag_regions'])}")
        if result["flag_regions"]:
            print(f"    FLAG: {', '.join(result['flag_regions'])}")
        if result["near_regions"]:
            print(f"    NEAR: {', '.join(result['near_regions'])}")

    total_flag = sum(len(r["flag_regions"]) for r in per_stem)
    total_near = sum(len(r["near_regions"]) for r in per_stem)
    flag_stems = sorted({r["stem"] for r in per_stem if r["flag_regions"]})
    near_stems = sorted({r["stem"] for r in per_stem if r["near_regions"]})

    report = {
        "root": str(root),
        "pass_threshold": pass_thr,
        "flag_threshold": flag_thr,
        "total_near_regions": total_near,
        "total_flag_regions": total_flag,
        "stems": {r["stem"]: r for r in per_stem},
    }
    (out_dir / "report.json").write_text(json.dumps(report, indent=2))
    print(f"\nwrote {out_dir / 'report.json'}")
    print(f"total FLAG regions: {total_flag}" + (f"  (stems: {', '.join(flag_stems)})" if flag_stems else ""))
    print(f"total NEAR regions: {total_near}" + (f"  (stems: {', '.join(near_stems)})" if near_stems else ""))
    return 1 if total_flag else 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", default=DEFAULT_ROOT)
    ap.add_argument("--pass", dest="pass_thr", type=float, default=6.0)
    ap.add_argument("--flag", dest="flag_thr", type=float, default=14.0)
    args = ap.parse_args()
    sys.exit(run(Path(args.root), args.pass_thr, args.flag_thr))


if __name__ == "__main__":
    main()
