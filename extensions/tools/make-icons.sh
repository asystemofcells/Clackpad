#!/usr/bin/env bash
# Draws the two extension icons with ImageMagick (original artwork, MIT like the code).
#   bash extensions/tools/make-icons.sh
# Each icon is drawn at 512 px and reduced to 64x64 (the size docs/EXTENSIONS.md asks for).
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
font=/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

# 1) Fret suggestions: a small keyboard with a word on a metal bar.
convert -size 400x110 gradient:'#F4F4F8-#8A8A98' "$tmp/bar.png"
convert -size 400x110 xc:black -fill white -draw 'roundrectangle 0,0 399,109 30,30' "$tmp/mask.png"
convert "$tmp/bar.png" "$tmp/mask.png" -alpha off -compose copy_opacity -composite "$tmp/metal.png"
keys=()
for r in 0 1 2; do
  n=5; [ "$r" = 2 ] && n=4
  for ((c = 0; c < n; c++)); do
    x=$((52 + c * 84 + (r == 1 ? 20 : 0) + (r == 2 ? 42 : 0))); y=$((240 + r * 88))
    keys+=(-draw "roundrectangle $x,$y $((x + 68)),$((y + 68)) 14,14")
  done
done
convert -size 512x512 xc:none -fill '#1B1B24' -draw 'roundrectangle 8,8 503,503 96,96' \
  "$tmp/metal.png" -geometry +56+70 -composite \
  -font "$font" -pointsize 76 -fill '#2A2A36' -annotate +142+152 'word' \
  -fill '#4A4A60' "${keys[@]}" \
  -resize 64x64 -depth 8 -strip "$here/blackberry-style-frets/icon.png"

# 2) Send to Obsidian: a page with a pen-line and an arrow leaving a keyboard row (no third-party mark).
convert -size 512x512 xc:none -fill '#1B1B24' -draw 'roundrectangle 8,8 503,503 96,96' \
  -fill '#ECEAF6' -draw 'roundrectangle 120,64 392,330 26,26' \
  -fill '#B9B4D6' -draw 'rectangle 160,128 352,142' -draw 'rectangle 160,176 352,190' -draw 'rectangle 160,224 300,238' \
  -fill '#7C6AE6' -draw 'polygon 256,470 168,368 228,368 228,300 284,300 284,368 344,368' \
  -fill '#4A4A60' -draw 'roundrectangle 64,400 148,452 12,12' -draw 'roundrectangle 364,400 448,452 12,12' \
  -resize 64x64 -depth 8 -strip "$here/send-to-obsidian/icon.png"
echo "wrote icons"
