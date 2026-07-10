#!/usr/bin/env node
// Settings-tile pipeline: renders the REAL keyboard (keyboard.html booted headless
// with an injected bridge) once per option family and screenshots true crops, so
// every visual option in Clackpad Config previews with the same size and accuracy
// as the Extra Rows & Rails tiles.
//
// Two kinds of asset:
//  - EXACT tiles (tile_<fam>_<value>.png): one true render per fixed option
//    (case colourway, fret colourway, chin material).
//  - TINT pairs (tile_<fam>_base.png + tile_<fam>_overlay.png): the family's
//    element rendered twice (invisible vs pure white); the white-minus-base diff
//    becomes a white-on-transparent overlay the app tints to ANY colour
//    (presets and the custom picker alike). Families: glyph, alt, trail, glow, lamp.
//
// Run:  node tools/settings-tiles/gen.js   (writes res/drawable-nodpi/tile_*.png)
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '../..');
const OUT = path.join(ROOT, 'app/src/main/res/drawable-nodpi');
const HTML = 'file://' + path.join(ROOT, 'app/src/main/assets/keyboard.html') + '?mode=port';
const PW = '/workspace/portfolio/node_modules/playwright';
const CHROME = '/opt/pw-browsers/chromium-1194/chrome-linux/chrome';
const TMP = path.join(__dirname, '.tmp');

const { chromium } = require(PW);

// Draw a snaking glide path across the mid keys so the trail overlay looks like a
// real swipe (points in CLIENT px, converted to design units in-page).
function trailPointsJs() {
  return `(()=>{
    const kb=document.getElementById('portkb');
    const r=kb.getBoundingClientRect();
    const q=document.querySelectorAll('.cpk.letterkey');
    let a=null,b=null; q.forEach(k=>{const s=k.querySelector('span');const ch=(s&&s.textContent||'').trim().toLowerCase();
      if(ch==='q')a=k.getBoundingClientRect(); if(ch==='f')b=k.getBoundingClientRect();});
    if(!a||!b) return 'nokeys';
    const scale=r.width/1637;
    const pts=[]; const N=26;
    for(let i=0;i<N;i++){
      const t=i/(N-1);
      const x=a.x+a.width*0.5+(b.x+b.width*0.5-(a.x+a.width*0.5))*t;
      const y=(a.y+a.height*0.5)+(b.y+b.height*0.5-(a.y+a.height*0.5))*t
        + Math.sin(t*Math.PI*2)*a.height*0.8;
      pts.push({x:(x-r.x)/scale, y:(y-r.y)/scale});
    }
    glidePath.length=0; pts.forEach(p=>glidePath.push(p));
    drawGlideTrail();
    return 'ok '+glidePath.length;
  })()`;
}

async function main() {
  fs.mkdirSync(OUT, { recursive: true });
  fs.mkdirSync(TMP, { recursive: true });
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] });

  // One fresh page per render: applyConfig() rebuilds, but a fresh boot avoids any
  // sticky state (shift, canvases) bleeding between renders.
  async function render(name, cfg, crop, post) {
    const ctx = await browser.newContext({ viewport: { width: 412, height: 920 }, deviceScaleFactor: 5 });
    await ctx.addInitScript(() => {
      window.AndroidBridge = new Proxy({}, { get: (t, p) => p === 'pointerReady' ? () => false : (() => {}) });
      window.FORCE_PORT = true;
    });
    const page = await ctx.newPage();
    const errs = []; page.on('pageerror', e => errs.push(e.message));
    await page.goto(HTML, { waitUntil: 'load' });
    await page.waitForTimeout(350);
    await page.evaluate((c) => { applyConfig(Object.assign({ preview: true }, c)); }, cfg);
    await page.waitForTimeout(350);
    if (post) await page.evaluate(post);
    await page.waitForTimeout(150);
    const rect = await page.evaluate(crop);
    if (!rect || !rect.w) throw new Error('no crop rect for ' + name + ' (' + JSON.stringify(rect) + ')');
    const file = path.join(TMP, name + '.png');
    await page.screenshot({ path: file, clip: { x: rect.x, y: rect.y, width: rect.w, height: rect.h } });
    if (errs.length) console.error('  JS errors in', name, errs.slice(0, 2));
    await ctx.close();
    console.log('rendered', name, Math.round(rect.w) + 'x' + Math.round(rect.h));
  }

  // Square crop centred on the E/R/D/F 2x2 key cluster.
  const keysCrop = `(()=>{
    const m={}; document.querySelectorAll('.cpk.letterkey').forEach(k=>{const s=k.querySelector('span');
      const ch=(s&&s.textContent||'').trim().toLowerCase(); if('erdf'.includes(ch)&&ch) m[ch]=k.getBoundingClientRect();});
    if(!m.e||!m.f) return null;
    const x0=m.e.x-4, y0=m.e.y-4, x1=m.f.x+m.f.width+4, y1=m.f.y+m.f.height+4;
    const w=x1-x0, h=y1-y0, side=Math.max(w,h);
    return {x:x0-(side-w)/2, y:y0-(side-h)/2, w:side, h:side};
  })()`;
  // Square crop centred on the middle fret bar (keys visible above and below).
  const fretCrop = `(()=>{
    const fr=document.querySelectorAll('.cpfret')[1]||document.querySelector('.cpfret');
    if(!fr) return null; const r=fr.getBoundingClientRect();
    const side=Math.max(r.height*7, 96);
    return {x:r.x+r.width*0.32, y:r.y+r.height/2-side/2, w:side, h:side};
  })()`;
  // Square crop centred on the chin strip.
  const chinCrop = `(()=>{
    const c=document.querySelector('.cpchin'); if(!c) return null;
    const r=c.getBoundingClientRect(); const side=Math.max(r.height*2.4, 84);
    return {x:r.x+r.width*0.34, y:r.y+r.height/2-side/2, w:side, h:Math.min(side, (window.innerHeight-r.y-1)- (r.height/2-side/2) + r.height/2)};
  })()`;
  // Square crop centred on the PRIMARY suggestion (the glow-tinted word).
  const stripCrop = `(()=>{
    const p=document.querySelector('.cprbn .pri')||document.querySelector('.pri');
    const s=document.querySelector('.cprbn'); if(!s) return null;
    const r=(p||s).getBoundingClientRect(); const sr=s.getBoundingClientRect();
    const side=Math.max(sr.height*1.9, 80);
    return {x:r.x+r.width/2-side/2, y:sr.y+sr.height/2-side/2, w:side, h:side};
  })()`;
  // Seed a live word so the strip shows real suggestions (primary word in --v).
  const seedSugg = `(()=>{ curWord='th'; typedBuffer='th'; refreshSugg(); return 'ok'; })()`;
  // Square crop centred on the caps/battery lamp under the spacebar.
  const lampCrop = `(()=>{
    const c=document.querySelector('.cpcaps'); if(!c) return null;
    const r=c.getBoundingClientRect(); const side=Math.max(r.width*2.6, 90);
    return {x:r.x+r.width/2-side/2, y:r.y+r.height/2-side/2, w:side, h:side};
  })()`;
  // Wider keys crop (Q..F span) for the glide trail.
  const trailCrop = `(()=>{
    const m={}; document.querySelectorAll('.cpk.letterkey').forEach(k=>{const s=k.querySelector('span');
      const ch=(s&&s.textContent||'').trim().toLowerCase(); if('qf'.includes(ch)&&ch) m[ch]=k.getBoundingClientRect();});
    if(!m.q||!m.f) return null;
    const x0=m.q.x+2, y0=m.q.y-8, x1=m.f.x+m.f.width, y1=m.f.y+m.f.height+8;
    const w=x1-x0, h=y1-y0, side=Math.max(w,h);
    return {x:x0, y:y0-(side-h)/2, w:side, h:side};
  })()`;

  // ── EXACT: case colourway ──
  for (const cw of ['black', 'silver', 'violet', 'forest', 'red', 'grey'])
    await render('tile_cw_' + cw, { colorway: cw }, keysCrop);
  // ── EXACT: case colourway per key style, so the colour tiles show the shape the
  //    user actually has selected (soft keeps using the plain tile_cw_* above) ──
  const CW_STYLES = ['sharp', 'angled', 'candy', 'jelly', 'holo'];
  for (const st of CW_STYLES)
    for (const cw of ['black', 'silver', 'violet', 'forest', 'red', 'grey'])
      await render('tile_cw_' + st + '_' + cw, { colorway: cw, keyStyle: st }, keysCrop);
  // ── EXACT: quick themes (the full preset bundle, rendered for real) ──
  const THEMES = {
    ortho:   { colorway: 'black',  keyStyle: 'holo',   fretColorway: 'silver' },
    classic: { colorway: 'black',  keyStyle: 'soft',   fretColorway: 'silver' },
    playful: { colorway: 'silver', keyStyle: 'candy',  fretColorway: 'silver', primaryEffect: 'shift', altEffect: 'shift' },
    fast:    { colorway: 'red',    keyStyle: 'angled', fretColorway: 'black' },
    vintage: { colorway: 'grey',   keyStyle: 'jelly',  fretColorway: 'silver' },
  };
  for (const [id, cfg] of Object.entries(THEMES))
    await render('tile_theme_' + id, cfg, keysCrop);

  // ── EXACT: fret colourway ──
  for (const fc of ['silver', 'black', 'violet', 'forest', 'gold'])
    await render('tile_fret_' + fc, { fretColorway: fc }, fretCrop);
  // ── EXACT: chin material ──
  for (const [val, name] of [['', 'default'], ['leather', 'leather'], ['carbon', 'carbon'],
                             ['marble', 'marble'], ['wood', 'wood'], ['metal', 'metal'], ['glass', 'glass']])
    await render('tile_chin_' + name, { chin: true, chinH: 64, chinBg: val, proUnlocked: true }, chinCrop);

  // ── TINT pairs ──
  await render('glyph_A', { primaryColor: 'transparent' }, keysCrop);
  await render('glyph_B', { primaryColor: '#ffffff', glyphBright: 1.0 }, keysCrop);
  await render('alt_A', { altGlyphs: true, altColor: 'transparent' }, keysCrop);
  await render('alt_B', { altGlyphs: true, altColor: '#ffffff' }, keysCrop);
  await render('trail_A', { swipeAcross: 'glide' }, trailCrop);
  await render('trail_B', { swipeAcross: 'glide', glideColor: '#ffffff', glideLen: 2.0 }, trailCrop, trailPointsJs());
  await render('glow_A', { glowColor: '#000000' }, stripCrop, seedSugg);
  await render('glow_B', { glowColor: '#ffffff' }, stripCrop, seedSugg);
  await render('lamp_A', { capsMode: 'battery', capsBar: true, battHighColor: '#000000' }, lampCrop,
    `typeof onBattery==='function'&&onBattery(80,false)`);
  await render('lamp_B', { capsMode: 'battery', capsBar: true, battHighColor: '#ffffff' }, lampCrop,
    `typeof onBattery==='function'&&onBattery(80,false)`);

  await browser.close();

  // Compose: exact tiles copy through (downscaled to 420px); tint pairs become
  // base + white-alpha overlay (diff of the white and invisible renders).
  const py = `
import os
from PIL import Image, ImageChops
TMP=${JSON.stringify(TMP)}; OUT=${JSON.stringify(OUT)}
SIZE=420
def load(n): return Image.open(os.path.join(TMP,n+'.png')).convert('RGBA')
def save(im,n):
    im=im.resize((SIZE,SIZE),Image.LANCZOS) if im.size[0]!=SIZE else im
    im.save(os.path.join(OUT,n+'.png'),optimize=True)
    print('wrote',n, os.path.getsize(os.path.join(OUT,n+'.png'))//1024,'KB')
for n in ['tile_cw_black','tile_cw_silver','tile_cw_violet','tile_cw_forest','tile_cw_red','tile_cw_grey',
         ]+['tile_cw_%s_%s'%(s,c) for s in ['sharp','angled','candy','jelly','holo']
                                  for c in ['black','silver','violet','forest','red','grey']]+[
          'tile_theme_ortho','tile_theme_classic','tile_theme_playful','tile_theme_fast','tile_theme_vintage',
          'tile_fret_silver','tile_fret_black','tile_fret_violet','tile_fret_forest','tile_fret_gold',
          'tile_chin_default','tile_chin_leather','tile_chin_carbon','tile_chin_marble',
          'tile_chin_wood','tile_chin_metal','tile_chin_glass']:
    im=load(n)
    if im.size[0]!=im.size[1]:
        side=min(im.size); im=im.crop((0,0,side,side))
    save(im,n)
for fam in ['glyph','alt','trail','glow','lamp']:
    A=load(fam+'_A'); B=load(fam+'_B')
    if A.size!=B.size:
        side=(min(A.size[0],B.size[0]),min(A.size[1],B.size[1]))
        A=A.crop((0,0,*side)); B=B.crop((0,0,*side))
    d=ImageChops.difference(A.convert('RGB'),B.convert('RGB'))
    alpha=d.convert('L').point(lambda v: min(255,int(v*1.2)))
    ov=Image.new('RGBA',A.size,(255,255,255,0)); ov.putalpha(alpha)
    if A.size[0]!=A.size[1]:
        side=min(A.size); A=A.crop((0,0,side,side)); ov=ov.crop((0,0,side,side))
    save(A,'tile_%s_base'%fam); save(ov,'tile_%s_overlay'%fam)
print('done')
`;
  execFileSync('python3', ['-c', py], { stdio: ['ignore', 'inherit', 'inherit'] });
}

main().catch(e => { console.error('FATAL', e); process.exit(1); });
