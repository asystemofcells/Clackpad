#!/usr/bin/env node
// Regenerates clackpad/app/src/main/assets/suite.json (the "whole house" list the
// app's The House screen shows) from https://asystemofcells.com.
//
// DEV-TIME ONLY. The app itself never fetches this: it reads the bundled JSON
// (scripts/audit_network_calls.sh is unaffected by this file). Run it by hand,
// review the diff, commit.
//
//   node scripts/refresh_suite.mjs            # rewrite the asset
//   node scripts/refresh_suite.mjs --check    # exit 1 if the asset would change
//   node scripts/refresh_suite.mjs --dir DIR  # read pages from a saved copy (DIR/<slug>.html,
//                                             # DIR/index.html) instead of curling, for offline checks
//
// What it reads (nothing is invented; a field the site does not state stays null):
//   /            roster order, names, links, accent colours and cell type of every app
//   /about       the one-line description of each cell type
//   /<slug>      each in-house app page: <meta description> (the one-liner),
//                the status pill (beta / soon / live), the page's own call to action
// It never reads, and the data never holds, anything about Google Play or ratings:
// `play` and `ageRating` are hand-maintained fields. This script only seeds `play` for a
// NEW app (state "beta" when the site says beta, "none" for other stated statuses, null
// when the site states no status) and PRESERVES the existing `play` / `ageRating` of every
// app already in the file. See docs/BRANDING.md.
//
// TLS is verified (curl with the system / proxy CA bundle); never add -k.
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const OUT = join(ROOT, 'clackpad/app/src/main/assets/suite.json');
const SITE = 'https://asystemofcells.com';
const SELF_ID = 'clackpad';

const args = process.argv.slice(2);
const CHECK = args.includes('--check');
const dirIdx = args.indexOf('--dir');
const DIR = dirIdx >= 0 ? args[dirIdx + 1] : null;

function get(slug) {
  if (DIR) return readFileSync(join(DIR, (slug || 'index') + '.html'), 'utf8');
  // A few retries: a cold edge or a proxy hiccup is not a reason to abandon a refresh.
  let last;
  for (let i = 0; i < 4; i++) {
    try {
      return execFileSync('curl', ['-sS', '-L', '--fail', '--max-time', '30', `${SITE}/${slug}`], {
        encoding: 'utf8', maxBuffer: 8 * 1024 * 1024,
      });
    } catch (e) { last = e; }
  }
  throw last;
}

const decode = (s) => s
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>')
  .replace(/&amp;/g, '&');
const strip = (s) => decode(s.replace(/<[^>]+>/g, ' ')).replace(/\s+/g, ' ').trim();

const GROUP_IDS = {
  'Daily cells': 'daily', 'Ambient cells': 'ambient', 'Maker cells': 'maker', 'Connective tissue': 'connective',
};

// ── home page: the roster ────────────────────────────────────────────────
const home = get('');
const tagline = (home.match(/<title>[^:<]*:\s*([^<]+)<\/title>/) || [])[1]?.trim() ?? null;
const roster = [];
const cardRe = /<a class="flow-fallback__card" href="([^"]+)"[^>]*style="--fb-accent:(#[0-9a-fA-F]{6})"[^>]*>\s*<span class="flow-fallback__name">([^<]+)<\/span>\s*<span class="flow-fallback__tissue">([^<]+)<\/span>/g;
for (const m of home.matchAll(cardRe)) {
  const [, href, accent, name, tissue] = m;
  const group = GROUP_IDS[decode(tissue).trim()];
  if (!group) throw new Error(`unknown cell type "${tissue}" for ${name}`);
  const external = /^https?:\/\//.test(href);
  roster.push({ name: decode(name).trim(), group, accent: accent.toUpperCase(), href, external });
}
if (roster.length < 10) throw new Error(`only ${roster.length} apps parsed from the home page: the markup changed, fix the script`);

// ── about page: the cell-type blurbs ─────────────────────────────────────
const about = get('about');
const groupTitles = Object.keys(GROUP_IDS);
const groups = groupTitles.map((title) => {
  const re = new RegExp(`<strong>${title}</strong>\\s*-\\s*([^<]+)</li>`);
  const blurb = (about.match(re) || [])[1];
  return { id: GROUP_IDS[title], title, blurb: blurb ? decode(blurb).trim() : null };
});

// ── per-app pages ────────────────────────────────────────────────────────
let previous = { apps: [] };
if (existsSync(OUT)) previous = JSON.parse(readFileSync(OUT, 'utf8'));
const prevById = new Map(previous.apps.map((a) => [a.id, a]));

const apps = [];
for (const r of roster) {
  const slug = r.external ? null : r.href.replace(/^\//, '');
  const id = slug ?? r.name.toLowerCase().replace(/[^a-z0-9]+/g, '-');
  const url = r.external ? r.href : `${SITE}${r.href}`;
  let blurb = null, status = null, cta = null;
  if (slug) {
    const html = get(slug);
    const d = html.match(/<meta name="description" content="([^"]*)"/);
    blurb = d ? decode(d[1]).trim() : null;
    const s = html.match(/class="status-pill status-pill--([a-z]+)"/);
    status = s ? s[1] : null;
    const c = html.match(/<a class="btn-primary"[^>]*>([^<]+)<\/a>/);
    cta = c ? strip(c[1]) : null;
  }
  const prev = prevById.get(id);
  apps.push({
    id,
    name: r.name,
    group: r.group,
    accent: r.accent,
    blurb,
    status,                 // exactly the site's own word: beta | soon | live | null (not stated)
    cta,                    // the site's call-to-action label, kept for reference
    url,
    external: r.external,   // true = the site links out to the app's own domain
    self: id === SELF_ID,
    // Hand-maintained: preserved across refreshes. See docs/BRANDING.md.
    // `play: null` = no store state to show (unknown, or not a Play app: a Figma plugin, a
    // typeface, a web tool). A new app is seeded from the site status; edit it by hand after.
    play: prev ? prev.play : (status ? { state: status === 'beta' ? 'beta' : 'none', url: null } : null),
    ageRating: prev ? prev.ageRating ?? null : null,
  });
}

const fetched = process.env.SUITE_FETCHED
  || (DIR ? previous.fetched : new Date().toISOString().slice(0, 10));
const out = { schema: 1, source: `${SITE}/`, fetched, tagline, groups, apps };
const text = JSON.stringify(out, null, 2) + '\n';

if (CHECK) {
  const same = existsSync(OUT) && readFileSync(OUT, 'utf8') === text;
  console.log(same ? 'suite.json is up to date' : 'suite.json would change');
  process.exit(same ? 0 : 1);
}
writeFileSync(OUT, text);
console.log(`wrote ${OUT}: ${apps.length} apps in ${groups.length} groups, fetched ${fetched}`);
