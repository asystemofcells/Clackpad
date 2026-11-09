#!/usr/bin/env node
// Jotpad — headless-Chromium proof that the shared word-graph page really renders NOTES.
//
// Robolectric cannot run a WebView, so this is the evidence that the reuse works: it loads the library's own
// graph.html (patched by NotesGraphPage) and its vendored g6.min.js in headless Chromium, answers the four
// *.wordgraph.local fake hosts from the files NotesGraphFixtureTest wrote — exactly what NotesGraphHost serves
// inside the app — and screenshots the result.
//
//   (cd clackpad && ./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.NotesGraphFixtureTest)
//   node scripts/notes_graph_check.mjs [fixtureDir] [outDir]
//
// Needs the `playwright` package and a Chromium (never `playwright install`):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers, NODE_PATH or PLAYWRIGHT_MODULE pointing at the package.
import { createRequire } from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..');
const fixture = path.resolve(process.argv[2] || path.join(repo, 'clackpad/app/build/notes-graph-fixture'));
const outDir = path.resolve(process.argv[3] || path.join(repo, 'clackpad/app/build/notes-graph-shots'));
const assets = path.join(repo, 'shared-libraries/word-graph/assets');
fs.mkdirSync(outDir, { recursive: true });

const require = createRequire(import.meta.url);
const pwPath = process.env.PLAYWRIGHT_MODULE || '/opt/node22/lib/node_modules/playwright';
const { chromium } = require(pwPath);

const CORS = { 'Access-Control-Allow-Origin': '*' };
const read = (p) => fs.readFileSync(p);

// What NotesGraphHost.respond does, in JS: 404 (never a pass-through) for a bad path under one of our hosts.
function answer(url) {
  const u = new URL(url);
  const notFound = { status: 404, headers: CORS, contentType: 'text/plain', body: '' };
  const ok = (type, body) => ({ status: 200, headers: CORS, contentType: type, body });
  switch (u.hostname) {
    case 'notes.wordgraph.local':
      return u.pathname === '/index.html' || u.pathname === '/' ? ok('text/html', read(path.join(fixture, 'page.html'))) : notFound;
    case 'graph.wordgraph.local': {
      const m = /^\/(nodes|edges|words)\.tsv$/.exec(u.pathname);
      return m ? ok('text/plain', read(path.join(fixture, m[1] + '.tsv'))) : notFound;
    }
    case 'vendor.wordgraph.local':
      return u.pathname === '/g6.min.js' ? ok('application/javascript', read(path.join(assets, 'vendor/g6.min.js'))) : notFound;
    case 'dict.wordgraph.local': {
      const m = /^\/defs\/([a-z_])\.txt$/.exec(u.pathname);
      return m ? ok('text/plain', read(path.join(fixture, 'defs', m[1] + '.txt'))) : notFound;
    }
    default:
      return null;
  }
}

const summary = fs.readFileSync(path.join(fixture, 'summary.txt'), 'utf8').split('\n')[0];
const wantNodes = Number(/nodes=(\d+)/.exec(summary)[1]);
const wantEdges = Number(/edges=(\d+)/.exec(summary)[1]);

const browser = await chromium.launch({ executablePath: process.env.CHROMIUM || '/opt/pw-browsers/chromium', args: ['--no-sandbox'] });
const results = [];
const problems = [];

async function open(name, query, viewport) {
  const ctx = await browser.newContext({ viewport, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  const errors = [];
  const external = [];
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message + ' @ ' + (e.stack || '').split('\n').slice(1, 4).join(' | ')));
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()); });
  // A recorded "host bridge": what the page hands the app when Open note is tapped.
  await page.addInitScript(() => { window.__opened = []; window.ClackpadNotes = { open: (id) => window.__opened.push(id) }; });
  await page.route('**/*', (route) => {
    const url = route.request().url();
    const a = answer(url);
    if (a) return route.fulfill(a);
    external.push(url);
    return route.abort();
  });
  await page.goto('https://notes.wordgraph.local/index.html' + query);
  await page.waitForFunction(() => window.__graph && document.getElementById('loading').classList.contains('hide'), null, { timeout: 15000 });
  await page.waitForTimeout(7500); // d3-force settles on wall-clock time; the page re-fits for ~6.5 s
  return { ctx, page, errors, external, name };
}

const phone = { width: 405, height: 860 };

// A REAL tap on a node's centre (not a synthetic event), via the graph's own coordinate transforms.
async function tapNode(page, lemma) {
  const t = await page.evaluate((l) => {
    const g = window.__graph; const d = g.getNodeData().find((n) => n.data.lemma === l);
    if (!d) return null;
    const vp = g.getViewportByCanvas(g.getElementPosition(d.id));
    const r = document.getElementById('graphContainer').getBoundingClientRect();
    return { id: d.id, x: r.left + vp[0], y: r.top + vp[1] };
  }, lemma);
  if (!t) return null;
  await page.mouse.move(t.x, t.y); await page.waitForTimeout(250);
  await page.mouse.click(t.x, t.y);
  await page.waitForSelector('#panel.open', { timeout: 5000 }).catch(async () => { await page.screenshot({ path: path.join(outDir, 'tap-failed.png') }); throw new Error(`tap on "${lemma}" at (${Math.round(t.x)},${Math.round(t.y)}) opened no panel`); });
  await page.waitForFunction(() => !/Looking up/.test(document.getElementById('panelGloss').textContent), null, { timeout: 5000 });
  return t;
}

// 1. whole graph
{
  const s = await open('all', '?all=1', phone);
  const counts = await s.page.evaluate(() => ({ n: window.__graph.getNodeData().length, e: window.__graph.getEdgeData().length, label: document.getElementById('countLabel').textContent }));
  results.push(`all: graph has ${counts.n} nodes / ${counts.e} edges (expected ${wantNodes} / ${wantEdges}); label "${counts.label}"`);
  if (counts.n !== wantNodes) problems.push(`all: ${counts.n} nodes, expected ${wantNodes}`);
  if (counts.e !== wantEdges) problems.push(`all: ${counts.e} edges, expected ${wantEdges}`);
  await s.page.screenshot({ path: path.join(outDir, 'notes-graph-all.png') });

  // tap a node: panel shows the excerpt and the Open note button; the button calls the host bridge
  const target = await tapNode(s.page, 'Lisbon trip');
  const panel = await s.page.evaluate(() => ({
    word: document.getElementById('panelWord').textContent, pos: document.getElementById('panelPos').textContent,
    gloss: document.getElementById('panelGloss').textContent, open: getComputedStyle(document.getElementById('panelOpen')).display,
    openLabel: document.getElementById('panelOpen').textContent,
  }));
  results.push(`panel: ${JSON.stringify(panel)}`);
  if (panel.word !== 'Lisbon trip') problems.push('panel word is ' + panel.word);
  if (!/Flights booked/.test(panel.gloss)) problems.push('panel gloss (note excerpt) is: ' + panel.gloss);
  if (panel.open === 'none') problems.push('Open note button hidden for a note node');
  await s.page.waitForTimeout(600); // the panel slides in over 180 ms
  await s.page.screenshot({ path: path.join(outDir, 'notes-graph-panel.png') });
  await s.page.click('#panelOpen');
  const opened = await s.page.evaluate(() => window.__opened);
  results.push(`Open note -> host bridge got ${JSON.stringify(opened)} (node id ${target.id})`);
  if (opened.length !== 1 || opened[0] !== String(target.id)) problems.push('Open note did not reach the bridge with the node id');
  // a stub offers "Write this note"; a tag hub offers nothing to open
  for (const [lemma, expect] of [['Call the dentist', 'Write this note'], ['#travel', null]]) {
    await s.page.click('#panelClose');
    await s.page.waitForTimeout(500);
    const t = await tapNode(s.page, lemma);
    if (!t) { problems.push('no node ' + lemma); continue; }
    const st = await s.page.evaluate(() => ({ d: getComputedStyle(document.getElementById('panelOpen')).display, t: document.getElementById('panelOpen').textContent, g: document.getElementById('panelGloss').textContent }));
    results.push(`${lemma}: open button display=${st.d} label="${st.t}" gloss="${st.g.slice(0, 60)}"`);
    if (expect === null ? st.d !== 'none' : (st.d === 'none' || st.t !== expect)) problems.push(`${lemma}: unexpected Open button (${st.d}, ${st.t})`);
  }
  if (s.external.length) problems.push('page tried to reach: ' + s.external.join(', '));
  problems.push(...s.errors.filter((e) => !/Failed to load resource/.test(e)).map((e) => 'all: ' + e));
  await s.ctx.close();
}

// 2. focus one note (ego-network) via ?word=
{
  const s = await open('focus', '?word=' + encodeURIComponent('Graph of notes'), phone);
  const counts = await s.page.evaluate(() => ({ n: window.__graph.getNodeData().length, e: window.__graph.getEdgeData().length, seed: window.__graph.getNodeData().filter((n) => n.data.isSeed).map((n) => n.data.lemma) }));
  results.push(`focus "Graph of notes" (1 hop): ${counts.n} nodes / ${counts.e} edges, seed ${JSON.stringify(counts.seed)}`);
  if (JSON.stringify(counts.seed) !== '["Graph of notes"]') problems.push('focus seed is ' + counts.seed);
  if (counts.n < 3 || counts.n >= wantNodes) problems.push('focus is not a neighbourhood: ' + counts.n);
  await s.page.screenshot({ path: path.join(outDir, 'notes-graph-focus.png') });
  problems.push(...s.errors.filter((e) => !/Failed to load resource/.test(e)).map((e) => 'focus: ' + e));
  await s.ctx.close();
}

// 3. numbers/unicode titles resolve through the '_' gloss shard; substring search finds titles
{
  const s = await open('search', '?word=' + encodeURIComponent('2026 reading list'), phone);
  const n = await s.page.evaluate(() => window.__graph.getNodeData().length);
  results.push(`digit-leading title "2026 reading list" focuses (${n} nodes)`);
  if (n < 2) problems.push('digit-leading title did not focus');
  await s.page.evaluate(() => { document.getElementById('searchBox').value = 'lisb'; });
  await s.page.press('#searchBox', 'Enter');
  await s.page.waitForTimeout(3000);
  const chips = await s.page.evaluate(() => Array.from(document.querySelectorAll('#senses .sense')).map((e) => e.textContent));
  results.push(`substring "lisb" -> chips ${JSON.stringify(chips)}`);
  if (!chips.some((c) => c.startsWith('Lisbon'))) problems.push('substring search found no Lisbon note: ' + chips);
  await s.page.evaluate(() => { document.getElementById('searchBox').value = '日本'; });
  await s.page.press('#searchBox', 'Enter');
  await s.page.waitForTimeout(3000);
  const jp = await s.page.evaluate(() => window.__graph.getNodeData().map((n) => n.data.lemma));
  results.push(`substring "日本" -> ${JSON.stringify(jp)}`);
  if (!jp.some((l) => l.startsWith('日本語'))) problems.push('unicode substring search failed');
  // a note title must never be parsed as HTML
  problems.push(...s.errors.filter((e) => !/Failed to load resource/.test(e)).map((e) => 'search: ' + e));
  await s.ctx.close();
}

// 4. landscape
{
  const s = await open('land', '?all=1', { width: 860, height: 405 });
  await s.page.screenshot({ path: path.join(outDir, 'notes-graph-landscape.png') });
  await s.ctx.close();
}

await browser.close();
console.log(results.join('\n'));
if (problems.length) { console.error('\nPROBLEMS:\n' + problems.join('\n')); process.exit(1); }
console.log('\nOK: notes graph renders through the shared page; screenshots in ' + outDir);
