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

// Pull every .cpk / .cpkb keycap rule out of keyboard.html so the preview is
// pixel-identical to the live keyboard. We grab the contiguous CSS block that
// defines the caps (from ".cpk{" up to the space bar rule).
function extractCss() {
  const start = HTML.indexOf('.cpk{position:absolute');
  const end = HTML.indexOf('/* Trapezoidal space bar */');
  if (start < 0 || end < 0) throw new Error('keycap CSS markers not found');
  return HTML.slice(start, end);
}

const SHAPES = ['soft', 'sharp', 'angled', 'candy', 'jelly', 'jellybean', 'blocky', 'holo', 'stone'];
const KEYCSS = extractCss();
// Light, colourway-independent identity shapes: their defining look IS the pale
// metal/plastic finish from the real hardware, so the tile skips the black
// --key-tint wash every other shape gets (that would just blacken them out and
// hide the whole point of the preview).
const LIGHT_SHAPES = new Set(['candy', 'jelly']);
// Stone's caps are already carved from near-black granite; the black wash would
// flatten the carved gradient, so it renders untinted like the light shapes.
LIGHT_SHAPES.add('stone');

function pageHtml(shape) {
  // 2x2 cluster: Q W (left/right) over A S (left/right). Keys are normally
  // position:absolute in the real layout; here we lay them in a static grid.
  // data-col (0/1) exercises "jelly"'s per-column arc; harmless elsewhere.
  const cls = shape === 'soft' ? 'cpkb' : 'cpkb ' + shape;
  // --key-tint matches the BLACK case colourway ([data-cw=black]) so the caps
  // read truly black like the real keyboard (not the bare metallic grey base).
  // The deck is the keyboard's near-black surface with a soft vignette, so each
  // tile looks like an actual crop of the keyboard — same vibe as the row tiles.
  // The light shapes above get their own authentic case finish instead.
  const deck = shape === 'candy'
    ? 'repeating-linear-gradient(91deg,rgba(255,255,255,.12) 0 1px,rgba(0,0,0,.035) 1px 2.5px),'
      + 'linear-gradient(177deg,#dfe1e5 0%,#cccfd4 42%,#b9bcc2 100%)'
    : shape === 'jelly'
    ? 'linear-gradient(178deg,#f4f4f4 0%,#e9e9e9 45%,#dbdbdb 100%)'
    : shape === 'stone'
    ? 'linear-gradient(180deg,#38373c 0%,#2c2b30 30%,#201f24 60%,#161519 100%)'
    : 'radial-gradient(120% 120% at 50% 36%,#1c1c20,#0d0d0f 70%,#070708)';
  // Stone: each sample key carries its own LED pip colour (set live by
  // mkCPkey's per-letter hash; inlined here since this page is static).
  const pips = shape === 'stone'
    ? ['#8a3f3f', '#7a7a42', '#8a7040', '#8a8245'] : ['', '', '', ''];
  const pipAttr = (i) => pips[i] ? ` style="--pip:${pips[i]}"` : '';
  const tint = LIGHT_SHAPES.has(shape) ? 'transparent' : 'rgba(0,0,0,.74)';
  return `<!doctype html><html><head><meta charset="utf-8"><style>
:root{--key-tint:${tint};--glyph:#f2f2f2;--glyph-a:1;--v:#c4c4cc;--vs:rgba(142,123,255,.5);}
*{margin:0;padding:0;box-sizing:border-box;}
/* Same stack as keyboard.html's body. Without an explicit font the standalone
   page falls back to headless Chromium's DEFAULT (a serif), which then gets
   baked into the PNGs - the picker tiles showed serif Q/W/A/S. */
html,body{background:#ffffff;
  font-family:"Inter",ui-sans-serif,system-ui,-apple-system,"Liberation Sans","DejaVu Sans",Arial,sans-serif;}
.deck{display:inline-block;padding:52px 48px;background:${deck};}
.grid{display:grid;grid-template-columns:158px 158px;grid-gap:16px;}
.cpk{position:relative!important;width:158px;height:146px;}
${KEYCSS}
</style></head><body>
<div class="deck ${cls}"><div class="grid">
  <div class="cpk letterkey" data-col="0"${pipAttr(0)}><span>Q</span></div>
  <div class="cpk letterkey r" data-col="1"${pipAttr(1)}><span>W</span></div>
  <div class="cpk letterkey" data-col="0"${pipAttr(2)}><span>A</span></div>
  <div class="cpk letterkey r" data-col="1"${pipAttr(3)}><span>S</span></div>
</div></div>
</body></html>`;
}

if (!fs.existsSync(OUT)) fs.mkdirSync(OUT, { recursive: true });
const tmp = path.join(__dirname, '.tmp');
if (!fs.existsSync(tmp)) fs.mkdirSync(tmp, { recursive: true });

// Oversized white canvas; the dark deck floats inside it and we crop to the deck
// afterwards (headless doesn't honour window height reliably). The tile reads as
// a real crop of the keyboard. CENTER_CROP in the picker fills the tile.
const W = 600, H = 560, SCALE = 3;
for (const shape of SHAPES) {
  const htmlFile = path.join(tmp, `cap_${shape}.html`);
  const outFile = path.join(OUT, `keycap_${shape}.png`);
  fs.writeFileSync(htmlFile, pageHtml(shape));
  execFileSync(CHROME, [
    '--headless', '--no-sandbox', '--disable-gpu', '--hide-scrollbars',
    `--force-device-scale-factor=${SCALE}`,
    `--window-size=${W},${H}`,
    `--screenshot=${outFile}`,
    'file://' + htmlFile,
  ], { stdio: ['ignore', 'ignore', 'inherit'] });
  console.log('wrote', outFile);
}

// Crop each tile to its dark deck (everything that isn't the white backdrop),
// using a uniform bbox across shapes so tiles are identical in size/centre.
const cropPy = `
import glob, os
from PIL import Image
files = sorted(glob.glob(os.path.join(${JSON.stringify(OUT)}, 'keycap_*.png')))
def deck_bbox(im):
    px = im.convert('RGB').load(); W,H = im.size
    xs=[]; ys=[]
    for y in range(0,H,2):
        for x in range(0,W,2):
            r,g,b = px[x,y]
            if r<235 or g<235 or b<235:  # not the white backdrop
                xs.append(x); ys.append(y)
    return (min(xs),min(ys),max(xs)+1,max(ys)+1)
boxes=[(f,Image.open(f),) for f in files]
bbs=[deck_bbox(im) for _,im in boxes]
l=min(b[0] for b in bbs); t=min(b[1] for b in bbs)
r=max(b[2] for b in bbs); bo=max(b[3] for b in bbs)
for f,im in boxes:
    im.crop((l,t,r,bo)).save(f); print('tile',os.path.basename(f),(r-l),'x',(bo-t))
`;
execFileSync('python3', ['-c', cropPy], { stdio: ['ignore', 'inherit', 'inherit'] });
console.log('done');
