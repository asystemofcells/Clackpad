#!/usr/bin/env node
// Dictionary > Map - headless-Chromium proof that the polished shared word-graph page frames its graph.
//
// Robolectric cannot run a WebView, so this loads the page exactly as GraphActivity serves it (the library's graph.html
// with DictionaryGraphPage's patch, written by DictionaryGraphPageTest) and its vendored g6.min.js in headless Chromium,
// answers the *.wordgraph.local hosts from the real WordNet files and defs, and checks at a 405x700 phone viewport that for
// "harbor" (1 hop and 2 hops): no node (nor its label) is outside the viewport, the first frame shows no stray node, no two
// visible labels read the same, the legend is collapsed to a button, and the sense pills are one row. Screenshots are kept.
//
//   (cd clackpad && ./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.DictionaryGraphPageTest)
//   node scripts/dictionary_graph_check.mjs [outDir]
//
// Needs the `playwright` package and a Chromium (never `playwright install`): PLAYWRIGHT_MODULE / CHROMIUM override the paths.
import { createRequire } from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..');
const outDir = path.resolve(process.argv[2] || path.join(repo, 'clackpad/app/build/dictionary-graph-shots'));
const assets = path.join(repo, 'shared-libraries/word-graph/assets');
const defs = path.join(repo, 'clackpad/app/src/main/assets/defs');
const pageFile = process.env.PAGE || path.join(repo, 'clackpad/app/build/dictionary-graph-fixture/page.html');
fs.mkdirSync(outDir, { recursive: true });

const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const CORS = { 'Access-Control-Allow-Origin': '*' };
const read = (p) => fs.readFileSync(p);

function answer(url) {
  const u = new URL(url);
  const notFound = { status: 404, headers: CORS, contentType: 'text/plain', body: '' };
  const ok = (type, body) => ({ status: 200, headers: CORS, contentType: type, body });
  switch (u.hostname) {
    case 'map.wordgraph.local': return ok('text/html', read(pageFile));
    case 'graph.wordgraph.local': {
      const m = /^\/(nodes|edges|words)\.tsv$/.exec(u.pathname);
      return m ? ok('text/plain', read(path.join(assets, 'graph', m[1] + '.tsv'))) : notFound;
    }
    case 'vendor.wordgraph.local': return u.pathname === '/g6.min.js' ? ok('application/javascript', read(path.join(assets, 'vendor/g6.min.js'))) : notFound;
    case 'dict.wordgraph.local': {
      const m = /^\/defs\/([a-z])\.txt$/.exec(u.pathname);
      return m ? ok('text/plain', read(path.join(defs, m[1] + '.txt'))) : notFound;
    }
    default: return null;
  }
}

const browser = await chromium.launch(process.env.CHROMIUM ? { executablePath: process.env.CHROMIUM } : {});
const results = [];
const problems = [];
const VIEW = { width: 405, height: 700 };

async function open(query) {
  const ctx = await browser.newContext({ viewport: VIEW, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error' && !/Failed to load resource/.test(m.text())) errors.push('console: ' + m.text()); });
  await page.route('**/*', (route) => { const a = answer(route.request().url()); return a ? route.fulfill(a) : route.abort(); });
  await page.goto('https://map.wordgraph.local/index.html' + query);
  return { ctx, page, errors };
}

// where every node (and its label) sits on screen, in CSS px
const geometry = () => {
  const g = window.__graph;
  const box = document.getElementById('graphContainer').getBoundingClientRect();
  return g.getNodeData().map((n) => {
    const b = g.getRenderBounds ? g.getRenderBounds(n.id) : null;
    const c = g.getViewportByCanvas(g.getElementPosition(n.id));
    let min = c, max = c;
    if (b && b.min && b.max) { min = g.getViewportByCanvas([b.min[0], b.min[1]]); max = g.getViewportByCanvas([b.max[0], b.max[1]]); }
    return { id: n.id, label: n.data.label || n.data.lemma, show: n.data.showLabel !== false,
      l: box.left + Math.min(min[0], max[0]), r: box.left + Math.max(min[0], max[0]), t: box.top + Math.min(min[1], max[1]), b: box.top + Math.max(min[1], max[1]) };
  });
};

for (const hops of [1, 2]) {
  const s = await open('?word=harbor');
  await s.page.waitForFunction(() => window.__graph && document.getElementById('loading').classList.contains('hide'), null, { timeout: 15000 });
  if (hops === 2) {
    await s.page.click('#hop2');
  }
  // first frame: right after the render starts, the graph is hidden (no lone node at a corner)
  await s.page.waitForTimeout(60);
  const early = await s.page.evaluate(() => ({ pending: document.getElementById('graphContainer').classList.contains('pending'), opacity: getComputedStyle(document.getElementById('graphContainer')).opacity }));
  results.push(`${hops} hop: first frame pending=${early.pending} opacity=${early.opacity}`);
  if (!early.pending) problems.push(`${hops} hop: the graph is visible in the first frame`);
  await s.page.waitForTimeout(7500);
  const st = await s.page.evaluate(() => ({
    pending: document.getElementById('graphContainer').classList.contains('pending'),
    count: document.getElementById('countLabel').textContent,
    legend: getComputedStyle(document.getElementById('legend')).display,
    toggle: document.getElementById('legendToggle') ? getComputedStyle(document.getElementById('legendToggle')).display : 'none',
    senses: (() => { const r = document.getElementById('senses'); const kids = [...r.children].map((c) => c.getBoundingClientRect().top); return { n: kids.length, oneRow: new Set(kids.map((t) => Math.round(t))).size <= 1, text: [...r.children].map((c) => c.textContent) }; })(),
    headerH: document.querySelector('header').getBoundingClientRect().height,
  }));
  const geo = await s.page.evaluate(geometry);
  const outside = geo.filter((n) => n.l < 0 || n.t < 0 || n.r > VIEW.width || n.b > VIEW.height);
  const shown = geo.filter((n) => n.show).map((n) => n.label);
  const dup = shown.filter((l, i) => shown.indexOf(l) !== i);
  results.push(`${hops} hop: ${geo.length} nodes (${st.count}), ${shown.length} labels drawn, outside viewport: ${outside.length}, duplicate labels: ${dup.length}, senses ${JSON.stringify(st.senses)}, legend=${st.legend}/${st.toggle}`);
  if (st.pending) problems.push(`${hops} hop: the graph never appeared`);
  if (geo.length < 5) problems.push(`${hops} hop: only ${geo.length} nodes`);
  if (outside.length) problems.push(`${hops} hop: nodes outside the viewport: ${JSON.stringify(outside)}`);
  if (dup.length) problems.push(`${hops} hop: duplicate drawn labels: ${dup}`);
  if (st.legend !== 'none' || st.toggle === 'none') problems.push(`${hops} hop: the legend is not collapsed to a button`);
  if (st.senses.n && !st.senses.oneRow) problems.push(`${hops} hop: the sense pills wrap`);
  await s.page.screenshot({ path: path.join(outDir, `harbor-${hops}hop.png`) });
  if (hops === 1 && st.toggle !== 'none') {
    await s.page.click('#legendToggle');
    await s.page.waitForTimeout(150);
    const open = await s.page.evaluate(() => getComputedStyle(document.getElementById('legend')).display);
    if (open === 'none') problems.push('the legend does not open on tap');
    await s.page.screenshot({ path: path.join(outDir, 'harbor-legend-open.png') });
  }
  problems.push(...s.errors.map((e) => `${hops} hop: ${e}`));
  await s.ctx.close();
}

await browser.close();
console.log(results.join('\n'));
if (problems.length) { console.error('\nPROBLEMS:\n' + problems.join('\n')); process.exit(1); }
console.log('\nOK: the Dictionary graph is framed; screenshots in ' + outDir);
