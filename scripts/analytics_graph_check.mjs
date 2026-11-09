#!/usr/bin/env node
// Analytics & Trends - headless-Chromium proof that the shared word-graph page really renders the USER'S WORDS.
//
// Robolectric cannot run a WebView, so this is the evidence that the reuse works: it loads the library's own graph.html
// (patched by AnalyticsGraphPage) and its vendored g6.min.js in headless Chromium, answers the four *.wordgraph.local fake
// hosts from the files AnalyticsGraphFixtureTest wrote - exactly what NotesGraphHost serves inside the app - and checks and
// screenshots the result: node sizes follow the frequency tier, the busiest words get the gold ring, typos link to their fixes,
// the panel shows the numbers, "Look up" reaches the host bridge.
//
//   (cd clackpad && ./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.AnalyticsGraphFixtureTest)
//   node scripts/analytics_graph_check.mjs [fixtureDir] [outDir]
//
// Needs the `playwright` package and a Chromium (never `playwright install`):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers, NODE_PATH or PLAYWRIGHT_MODULE pointing at the package.
import { createRequire } from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..');
const fixture = path.resolve(process.argv[2] || path.join(repo, 'clackpad/app/build/analytics-graph-fixture'));
const outDir = path.resolve(process.argv[3] || path.join(repo, 'clackpad/app/build/analytics-graph-shots'));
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

const summaryLines = fs.readFileSync(path.join(fixture, 'summary.txt'), 'utf8').split('\n');
const wantNodes = Number(/nodes=(\d+)/.exec(summaryLines[0])[1]);
const wantEdges = Number(/edges=(\d+)/.exec(summaryLines[0])[1]);
const tiers = new Map(summaryLines.slice(1).filter(Boolean).map((l) => { const [, , t, ...label] = l.split('\t'); return [label.join('\t'), Number(t)]; }));

const browser = await chromium.launch({ executablePath: process.env.CHROMIUM || '/opt/pw-browsers/chromium', args: ['--no-sandbox'] });
const results = [];
const problems = [];

async function open(name, query, viewport) {
  const ctx = await browser.newContext({ viewport, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  const errors = [];
  const external = [];
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()); });
  // A recorded "host bridge": what the page hands the app when Look up is tapped.
  await page.addInitScript(() => { window.__opened = []; window.ClackpadWords = { open: (id) => window.__opened.push(id) }; });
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
  await page.waitForSelector('#panel.open', { timeout: 5000 }).catch(async () => { await page.screenshot({ path: path.join(outDir, 'tap-failed.png') }); throw new Error(`tap on "${lemma}" opened no panel`); });
  await page.waitForFunction(() => !/Looking up/.test(document.getElementById('panelGloss').textContent), null, { timeout: 5000 });
  return t;
}

// 1. the whole graph
{
  const s = await open('all', '?all=1', phone);
  const counts = await s.page.evaluate(() => ({ n: window.__graph.getNodeData().length, e: window.__graph.getEdgeData().length, label: document.getElementById('countLabel').textContent }));
  results.push(`all: graph has ${counts.n} nodes / ${counts.e} edges (expected ${wantNodes} / ${wantEdges}); label "${counts.label}"`);
  if (counts.n !== wantNodes) problems.push(`all: ${counts.n} nodes, expected ${wantNodes}`);
  if (counts.e !== wantEdges) problems.push(`all: ${counts.e} edges, expected ${wantEdges}`);

  // size follows the frequency tier; the busiest words get the gold ring; typos are pink ellipses, the hub an amber diamond
  const style = await s.page.evaluate(() => {
    const g = window.__graph;
    return g.getNodeData().map((n) => {
      const st = g.getElementRenderStyle ? g.getElementRenderStyle(n.id) : {};
      return { lemma: n.data.lemma, pos: n.data.pos, size: st.size, stroke: st.stroke, lineWidth: st.lineWidth };
    });
  });
  const by = new Map(style.map((x) => [x.lemma, x]));
  const size = (l) => { const v = by.get(l)?.size; return Array.isArray(v) ? v[0] : v; };
  results.push(`sizes: project=${size('project')} (tier ${tiers.get('project')}), coffee=${size('coffee')} (tier ${tiers.get('coffee')}), chai=${size('chai')} (tier ${tiers.get('chai')})`);
  if (!(size('project') > size('coffee') && size('coffee') >= size('chai'))) problems.push('node size does not follow frequency');
  if (by.get('project')?.stroke !== '#FFD166') problems.push('the busiest word has no gold ring: ' + by.get('project')?.stroke);
  if (by.get('chai')?.stroke === '#FFD166') problems.push('a rare word has the gold ring');
  results.push(`ring: project ${by.get('project')?.stroke} w${by.get('project')?.lineWidth}; chai ${by.get('chai')?.stroke}`);
  await s.page.screenshot({ path: path.join(outDir, 'words-graph-all.png') });

  // tap a word: the panel shows its numbers and Look up reaches the host bridge
  const target = await tapNode(s.page, 'project');
  const panel = await s.page.evaluate(() => ({ word: document.getElementById('panelWord').textContent, gloss: document.getElementById('panelGloss').textContent, open: getComputedStyle(document.getElementById('panelOpen')).display, label: document.getElementById('panelOpen').textContent }));
  results.push(`panel: ${JSON.stringify(panel)}`);
  if (panel.word !== 'project') problems.push('panel word is ' + panel.word);
  if (!/Typed 142 times/.test(panel.gloss)) problems.push('panel gloss (the word statistics) is: ' + panel.gloss);
  if (panel.open === 'none' || panel.label !== 'Look up in Dictionary') problems.push('Look up button missing for a word: ' + JSON.stringify(panel));
  await s.page.waitForTimeout(600);
  await s.page.screenshot({ path: path.join(outDir, 'words-graph-panel.png') });
  await s.page.click('#panelOpen');
  const opened = await s.page.evaluate(() => window.__opened);
  results.push(`Look up -> host bridge got ${JSON.stringify(opened)} (node id ${target.id})`);
  if (opened.length !== 1 || opened[0] !== String(target.id)) problems.push('Look up did not reach the bridge with the node id');

  // a typo: its panel says what autocorrect did and offers to look up the correction; the hub offers nothing
  for (const [lemma, glossRe, expectLabel] of [['teh', /changed .teh. to .the. 31 times.*stuck 93%/, 'Look up the correction'], ['your words', /words that are yours/, null]]) {
    await s.page.click('#panelClose'); await s.page.waitForTimeout(500);
    const t = await tapNode(s.page, lemma);
    if (!t) { problems.push('no node ' + lemma); continue; }
    const st = await s.page.evaluate(() => ({ d: getComputedStyle(document.getElementById('panelOpen')).display, t: document.getElementById('panelOpen').textContent, g: document.getElementById('panelGloss').textContent }));
    results.push(`${lemma}: open display=${st.d} label="${st.t}" gloss="${st.g.slice(0, 90)}"`);
    if (!glossRe.test(st.g)) problems.push(`${lemma}: gloss is "${st.g}"`);
    if (expectLabel === null ? st.d !== 'none' : (st.d === 'none' || st.t !== expectLabel)) problems.push(`${lemma}: unexpected Look up button (${st.d}, ${st.t})`);
  }
  // the legend speaks words, not WordNet
  const legend = await s.page.evaluate(() => document.getElementById('legend').textContent);
  results.push(`legend: ${legend.replace(/\s+/g, ' ').trim()}`);
  for (const must of ['word you type', 'misspelling', 'autocorrected to', 'you kept your spelling']) if (!legend.includes(must)) problems.push('legend lacks: ' + must);
  if (/noun|verb|adjective|hypernym|meronym/i.test(legend)) problems.push('legend still has WordNet wording');
  if (s.external.length) problems.push('page tried to reach: ' + s.external.join(', '));
  problems.push(...s.errors.filter((e) => !/Failed to load resource/.test(e)).map((e) => 'all: ' + e));
  await s.ctx.close();
}

// 2. focus one word (ego-network) and search by substring
{
  const s = await open('focus', '?word=' + encodeURIComponent('teh'), phone);
  const counts = await s.page.evaluate(() => ({ n: window.__graph.getNodeData().length, seed: window.__graph.getNodeData().filter((n) => n.data.isSeed).map((n) => n.data.lemma) }));
  results.push(`focus "teh" (1 hop): ${counts.n} nodes, seed ${JSON.stringify(counts.seed)}`);
  if (JSON.stringify(counts.seed) !== '["teh"]' || counts.n < 2 || counts.n >= wantNodes) problems.push('focus is not a neighbourhood: ' + JSON.stringify(counts));
  await s.page.screenshot({ path: path.join(outDir, 'words-graph-focus.png') });
  await s.page.evaluate(() => { document.getElementById('searchBox').value = 'proj'; });
  await s.page.press('#searchBox', 'Enter');
  await s.page.waitForTimeout(3000);
  const lemmas = await s.page.evaluate(() => window.__graph.getNodeData().map((n) => n.data.lemma));
  results.push(`substring "proj" -> ${JSON.stringify(lemmas)}`);
  if (!lemmas.includes('project')) problems.push('substring search found no "project"');
  problems.push(...s.errors.filter((e) => !/Failed to load resource/.test(e)).map((e) => 'focus: ' + e));
  await s.ctx.close();
}

// 3. landscape
{
  const s = await open('land', '?all=1', { width: 860, height: 405 });
  await s.page.screenshot({ path: path.join(outDir, 'words-graph-landscape.png') });
  await s.ctx.close();
}

await browser.close();
console.log(results.join('\n'));
if (problems.length) { console.error('\nPROBLEMS:\n' + problems.join('\n')); process.exit(1); }
console.log('\nOK: the word graph renders through the shared page; screenshots in ' + outDir);
