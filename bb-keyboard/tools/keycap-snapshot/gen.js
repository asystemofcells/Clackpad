#!/usr/bin/env node
// Key-snapshot pipeline: renders the REAL keycap CSS (pulled verbatim from
// assets/keyboard.html) for each key shape, screenshots a 2x2 cluster with
// headless Chromium, and writes res/drawable-nodpi/keycap_<shape>.png so the
// Settings key-shape picker shows true-to-life previews instead of hand-drawn
// approximations.
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '../..');
const HTML = fs.readFileSync(path.join(ROOT, 'app/src/main/assets/keyboard.html'), 'utf8');
const OUT = path.join(ROOT, 'app/src/main/res/drawable-nodpi');
const CHROME = '/opt/pw-browsers/chromium-1194/chrome-linux/chrome';

// Pull every .bbk / .bbkb keycap rule out of keyboard.html so the preview is
// pixel-identical to the live keyboard. We grab the contiguous CSS block that
// defines the caps (from ".bbk{" up to the space bar rule).
function extractCss() {
  const start = HTML.indexOf('.bbk{position:absolute');
  const end = HTML.indexOf('/* Trapezoidal space bar */');
  if (start < 0 || end < 0) throw new Error('keycap CSS markers not found');
  return HTML.slice(start, end);
}

const SHAPES = ['soft', 'sharp', 'angled', 'candy', 'jellybean', 'blocky'];
const KEYCSS = extractCss();

function pageHtml(shape) {
  // 2x2 cluster: Q W (left/right) over A S (left/right). Keys are normally
  // position:absolute in the real layout; here we lay them in a static grid.
  const cls = shape === 'soft' ? 'bbkb' : 'bbkb ' + shape;
  return `<!doctype html><html><head><meta charset="utf-8"><style>
:root{--key-tint:rgba(0,0,0,0);--glyph:#f2f2f2;--glyph-a:1;--v:#c4c4cc;--vs:rgba(142,123,255,.5);}
*{margin:0;padding:0;box-sizing:border-box;}
html,body{background:transparent;}
.wrap{display:inline-block;padding:24px;}
.grid{display:grid;grid-template-columns:152px 152px;grid-gap:14px;}
.bbk{position:relative!important;width:152px;height:142px;}
${KEYCSS}
</style></head><body>
<div class="wrap"><div class="${cls}"><div class="grid">
  <div class="bbk letterkey"><span>Q</span></div>
  <div class="bbk letterkey r"><span>W</span></div>
  <div class="bbk letterkey"><span>A</span></div>
  <div class="bbk letterkey r"><span>S</span></div>
</div></div></div>
</body></html>`;
}

if (!fs.existsSync(OUT)) fs.mkdirSync(OUT, { recursive: true });
const tmp = path.join(__dirname, '.tmp');
if (!fs.existsSync(tmp)) fs.mkdirSync(tmp, { recursive: true });

// Cluster is 2*152 + 14 gap + 2*20 pad = 358 wide, 2*142 + 14 + 40 = 338 tall.
// Give the window generous head/foot room; headless centres differently than the
// CSS box, so we crop to content afterwards.
const W = 380, H = 420, SCALE = 3;
for (const shape of SHAPES) {
  const htmlFile = path.join(tmp, `cap_${shape}.html`);
  const outFile = path.join(OUT, `keycap_${shape}.png`);
  fs.writeFileSync(htmlFile, pageHtml(shape));
  execFileSync(CHROME, [
    '--headless', '--no-sandbox', '--disable-gpu', '--hide-scrollbars',
    '--default-background-color=00000000',
    `--force-device-scale-factor=${SCALE}`,
    `--window-size=${W},${H}`,
    `--screenshot=${outFile}`,
    'file://' + htmlFile,
  ], { stdio: ['ignore', 'ignore', 'inherit'] });
  console.log('wrote', outFile);
}

// Trim transparent borders to a tight, uniform bounding box across all shapes so
// every tile is centred identically. Done with PIL (no extra npm deps).
const cropPy = `
import glob, os
from PIL import Image
files = sorted(glob.glob(os.path.join(${JSON.stringify(OUT)}, 'keycap_*.png')))
imgs = [(f, Image.open(f).convert('RGBA')) for f in files]
# union bbox of all caps so the crop is consistent shape-to-shape
boxes = [im.getbbox() for _, im in imgs]
l = min(b[0] for b in boxes); t = min(b[1] for b in boxes)
r = max(b[2] for b in boxes); b = max(b[3] for b in boxes)
m = 18
for f, im in imgs:
    L = max(0, l - m); T = max(0, t - m)
    R = min(im.width, r + m); B = min(im.height, b + m)
    im.crop((L, T, R, B)).save(f)
    print('cropped', os.path.basename(f), R-L, 'x', B-T)
`;
execFileSync('python3', ['-c', cropPy], { stdio: ['ignore', 'inherit', 'inherit'] });
console.log('done');
