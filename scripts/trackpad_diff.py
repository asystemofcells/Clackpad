#!/usr/bin/env python3
"""trackpad_diff.py — item3-k: the trackpad harness (scripts/trackpad_ref.mjs +
NativeTrackpadRenderTest.kt) used to emit only side-by-side PNGs — no numeric
score, so a real colour/geometry regression could sit in the compare/ folder
forever with nobody able to tell "this looks a little off" from "this is a
genuine FLAG" without eyeballing every pixel. This is the trackpad's own
sibling of scripts/skin_parity_diff.py's per-stem scoring, deliberately kept
tiny: unlike the keyboard board, every trackpad state is captured at the SAME
fixed 124x124 box on both sides (scripts/trackpad_ref.mjs's SIDE_PX /
NativeTrackpadRenderTest.SIDE_PX), so there is no per-region geometry to
derive — one whole-image mean/p95/max score per stem is the whole comparison.

Reuses skin_parity_diff.py's own diff_image/mean_p95_max/verdict functions
(imported, not re-implemented) so a threshold or diff-math change in one
place stays in sync across every harness in this repo.

Inputs expected under --root (default matches trackpad_ref.mjs's OUT_DIR's
sibling and NativeTrackpadRenderTest's OUTPUT_DIR):
  trackpad-ref/<stem>.png   (from scripts/trackpad_ref.mjs)
  trackpad/<stem>.png       (from NativeTrackpadRenderTest, -Dskinparity=1)

Outputs:
  <root>/trackpad-diff/<stem>.png   [ref | native | diff] sheet
  <root>/trackpad-diff/report.json  per-stem mean/p95/max + PASS/NEAR/FLAG

Usage:
  python3 scripts/trackpad_diff.py [--root DIR] [--pass 6] [--flag 14]
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

# Reuse the already-reviewed diff primitives rather than re-implement them —
# see this file's own module doc for why.
sys.path.insert(0, str(Path(__file__).resolve().parent))
from skin_parity_diff import (  # noqa: E402
    diff_image, draw_title_bar, hconcat, load_rgba, mean_p95_max, scale_to_width, verdict,
)

DEFAULT_ROOT = "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity"


def run(root: Path, pass_thr: float, flag_thr: float) -> int:
    ref_dir = root / "trackpad-ref"
    nat_dir = root / "trackpad"
    out_dir = root / "trackpad-diff"
    out_dir.mkdir(parents=True, exist_ok=True)

    ref_stems = {p.stem for p in ref_dir.glob("*.png")} if ref_dir.is_dir() else set()
    nat_stems = {p.stem for p in nat_dir.glob("*.png")} if nat_dir.is_dir() else set()
    stems = sorted(ref_stems & nat_stems)
    missing = (ref_stems | nat_stems) - (ref_stems & nat_stems)
    for m in sorted(missing):
        print(f"warning: '{m}' only found on one side (ref={m in ref_stems} native={m in nat_stems})", file=sys.stderr)

    if not stems:
        print(f"no matching stems found under {ref_dir} and {nat_dir}", file=sys.stderr)
        (out_dir / "report.json").write_text(json.dumps(
            {"root": str(root), "pass_threshold": pass_thr, "flag_threshold": flag_thr, "stems": {}}, indent=2,
        ))
        return 1

    stem_reports = {}
    flag_stems = []
    near_stems = []
    for stem in stems:
        ref_im = load_rgba(ref_dir / f"{stem}.png")
        nat_im = load_rgba(nat_dir / f"{stem}.png")
        if ref_im.size != nat_im.size:
            print(f"  ! {stem}: size mismatch ref={ref_im.size} native={nat_im.size} (both should be the harness's fixed SIDE_PX square)")
            w = min(ref_im.width, nat_im.width)
            h = min(ref_im.height, nat_im.height)
            ref_im = ref_im.crop((0, 0, w, h))
            nat_im = nat_im.crop((0, 0, w, h))

        diff_im, per_pixel = diff_image(ref_im, nat_im)
        stats = mean_p95_max(per_pixel)
        stats["verdict"] = verdict(stats["mean"], pass_thr, flag_thr)
        stem_reports[stem] = stats
        if stats["verdict"] == "FLAG":
            flag_stems.append(stem)
        elif stats["verdict"] == "NEAR":
            near_stems.append(stem)
        print(f"  {stem}: mean={stats['mean']:.2f} p95={stats['p95']:.2f} max={stats['max']:.2f} [{stats['verdict']}]")

        row = hconcat([scale_to_width(ref_im, 300), scale_to_width(nat_im, 300), scale_to_width(diff_im, 300)], gap=6)
        title = f"{stem}   mean-abs-diff={stats['mean']:.2f}  p95={stats['p95']:.2f}  max={stats['max']:.2f}  [{stats['verdict']}]"
        draw_title_bar(row, title).convert("RGB").save(out_dir / f"{stem}.png")

    report = {
        "root": str(root),
        "pass_threshold": pass_thr,
        "flag_threshold": flag_thr,
        "stems": stem_reports,
        "total_flag_stems": len(flag_stems),
        "total_near_stems": len(near_stems),
    }
    (out_dir / "report.json").write_text(json.dumps(report, indent=2))
    print(f"\nwrote {out_dir / 'report.json'}")
    print(f"total FLAG stems: {len(flag_stems)}" + (f" ({', '.join(flag_stems)})" if flag_stems else ""))
    print(f"total NEAR stems: {len(near_stems)}" + (f" ({', '.join(near_stems)})" if near_stems else ""))
    return 1 if flag_stems else 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", default=DEFAULT_ROOT)
    ap.add_argument("--pass", dest="pass_thr", type=float, default=6.0)
    ap.add_argument("--flag", dest="flag_thr", type=float, default=14.0)
    args = ap.parse_args()
    sys.exit(run(Path(args.root), args.pass_thr, args.flag_thr))


if __name__ == "__main__":
    main()
