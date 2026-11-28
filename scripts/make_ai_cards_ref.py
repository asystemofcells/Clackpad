#!/usr/bin/env python3
"""Cut the compact design reference that AiCardDesignRenderTest compares against, from the user's render.

    python3 scripts/make_ai_cards_ref.py <ee82d7bb-image.png> [out.png]

Input: the user's 1225 x 614 design render of the AI tab (four 276 x 396 cards at x 28 / 326 / 624 / 922,
y 32). Output (default clackpad/app/src/test/resources/design/ai_cards_ref.png, ~19 KB, 8-bit grey):
  - A (0,0)    400 x 100  the four icons, 100 x 100 each, cropped at (88,125) of each card (grey levels);
  - B (400,0)  190 x 54   the first card's label, cropped at (55,322);
  - C (0,100) 1104 x 396  the four ghost watermarks as binary masks (the step over the card's gradient is
                           5.7..20 levels, i.e. 5 % white, away from the bright icon / label ink).
No other part of the render is kept, so the unit tests need neither the original image nor a device.
"""
import os
import sys

import numpy as np
from PIL import Image

src = sys.argv[1]
out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
    os.path.dirname(os.path.abspath(__file__)), '..', 'clackpad', 'app', 'src', 'test', 'resources', 'design', 'ai_cards_ref.png')
os.makedirs(os.path.dirname(out), exist_ok=True)

rgb = np.array(Image.open(src).convert('RGB')).astype(float)
lum = rgb.mean(axis=2)
cards = [28, 326, 624, 922]
top = np.array([0x20, 0x20, 0x2C], float)
bot = np.array([0x15, 0x16, 0x18], float)
img = np.zeros((100 + 396, 1104), np.uint8)

for i, x0 in enumerate(cards):
    img[0:100, i * 100:(i + 1) * 100] = np.clip(lum[32 + 125:32 + 225, x0 + 88:x0 + 188], 0, 255).astype(np.uint8)
img[0:54, 400:590] = np.clip(lum[32 + 322:32 + 376, 28 + 55:28 + 245], 0, 255).astype(np.uint8)

ys = (np.arange(396) + 0.5) / 414.0
for i, x0 in enumerate(cards):
    sub = rgb[32:428, x0:x0 + 276]
    grad = top[None, :] * (1 - ys[:, None]) + bot[None, :] * ys[:, None]
    dl = (sub - grad[:, None, :]).mean(axis=2)
    ghost = (dl > 5.7) & (dl < 20)
    bright = (dl >= 20) | (dl < -2)
    near = bright.copy()
    for dy in range(-3, 4):
        for dx in range(-3, 4):
            near |= np.roll(np.roll(bright, dy, 0), dx, 1)
    ghost &= ~near
    img[100:100 + 396, i * 276:(i + 1) * 276] = ghost.astype(np.uint8) * 255

Image.fromarray(img, 'L').save(out, optimize=True)
print(out, os.path.getsize(out), 'bytes')
