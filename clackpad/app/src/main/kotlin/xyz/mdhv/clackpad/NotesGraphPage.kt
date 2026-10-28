package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * What the shared `word-graph` page loads from the fake `graph.wordgraph.local` / `dict.wordgraph.local` hosts: the three
 * TSV files and the gloss shards. [NotesGraphData] (notes) and [AnalyticsGraphData] (the user's words) both produce one,
 * and [NotesGraphHost] serves either - one host, two data sources, no second copy of the host contract.
 */
interface WordGraphFeed {
    /** `label TAB pos` per line; a node's id is its zero-based line number. */
    val nodesTsv: String
    /** `idA,code,idB` per line, ids in base 36. */
    val edgesTsv: String
    /** `lower-label TAB id[,id]` per line. */
    val wordsTsv: String
    /** Contents of `defs/<letter>.txt` ("" when none). */
    fun glossShard(letter: Char): String
}

/**
 * The part of the serve-time patch over the library's `graph.html` that every host of the shared page needs, whatever its
 * data is: a phone header, an All button (`?all=1`), a panel button that hands the tapped node back to the host through
 * `window.<bridge>.open(id)`, a title search that matches substrings, gloss shards for labels that do not start with a-z,
 * labels shown as text and never HTML (the page has a host bridge, and labels are user text), and the all-seeds fix.
 * Extracted from [NotesGraphPage] unchanged so [AnalyticsGraphPage] does not carry a second copy; every anchor is an
 * EXACT string that must occur once in the vendored file, [apply] refuses (null) otherwise, and the tests pin every one.
 */
internal object GraphPagePatches {

    /**
     * The behaviour entries. [bridge] is the `window.<bridge>` object the host injects; [defaultOpenLabel] is the panel
     * button's initial text; [openLabelJs] is a JS expression of the tapped node `n` giving that button's label while it
     * is visible; [hideOpenJs] is a JS condition on `n` that hides it (a hub node has nothing to open).
     */
    fun behaviour(bridge: String, defaultOpenLabel: String, openLabelJs: String, hideOpenJs: String): List<Pair<String, String>> = listOf(
        // a phone header has room for the search box and three buttons, not the node/edge count as well
        "</style>\n</head>" to "@media (max-width:520px){ #countLabel{display:none} .hopBtn{padding:7px 10px} }\n</style>\n</head>",
        // ── behaviour ──
        // a header button for the whole-graph view and a panel button that hands a node back to the host
        "<button class=\"hopBtn\" id=\"hop2\" data-hops=\"2\">2 hops</button>" to
            "<button class=\"hopBtn\" id=\"hop2\" data-hops=\"2\">2 hops</button>\n    <button class=\"hopBtn\" id=\"hopAll\">All</button>",
        "<button class=\"pBtn\" id=\"panelExpand\">Expand this node's neighbours</button>" to
            "<button class=\"pBtn\" id=\"panelExpand\">Expand this node's neighbours</button>\n    <button class=\"pBtn\" id=\"panelOpen\">$defaultOpenLabel</button>",
        // a title typed in the search box matches by substring when there is no exact title
        "return WORDS.get(w) || null;" to "return WORDS.get(w) || __notesFuzzy(w);",
        // gloss shards for titles that do not start with a-z (digits, emoji, other scripts) live in `_`
        "    if (letter < 'a' || letter > 'z') return Promise.resolve(null);" to
            "    if (letter < 'a' || letter > 'z') letter = '_';",
        // a label is user text: never let it be parsed as HTML (the page has a host bridge)
        "el.innerHTML = (n.lemma || word) + '<span class=\"pos\">' + (n.pos || '') + '</span>';" to
            "el.textContent = (n.lemma || word);",
        // in the whole-graph view every node is a seed; only a real focus (a few seeds) gets the big accent ring
        "isSeed: seedSet.has(id) }" to "isSeed: seedSet.has(id) && seedSet.size < 8 }",
        "    els.panel.classList.add('open');" to
            "    els.panel.classList.add('open');\n    if (window.__notesOnPanel) window.__notesOnPanel(n);",
        "    if (w) { els.searchBox.value = w; renderWord(w, currentHops); }" to
            "    if (w) { els.searchBox.value = w; renderWord(w, currentHops); }\n" +
            "    else if (/[?&]all=1/.test(location.search)) { showAll(); }",
        "  els.panelClose.addEventListener('click', closePanel);" to (injectedJs(bridge, openLabelJs, hideOpenJs) + "  els.panelClose.addEventListener('click', closePanel);"),
    )

    private fun injectedJs(bridge: String, openLabelJs: String, hideOpenJs: String): String = """
  // ── host additions (host-side patch, see NotesGraphPage.kt / GraphPagePatches) ──────────────
  var __openBtn = document.getElementById('panelOpen');
  // Called by openPanel(n) after the panel opens: hub nodes have nothing to open.
  window.__notesOnPanel = function(n){
    if ($hideOpenJs) { __openBtn.style.display = 'none'; return; }
    __openBtn.style.display = 'block';
    __openBtn.textContent = $openLabelJs;
  };
  __openBtn.addEventListener('click', function(){
    if (currentSelectedId == null) return;
    if (window.$bridge) window.$bridge.open(String(parseInt(currentSelectedId, 10)));
  });
  function showAll(){
    var ids = [];
    for (var i = 0; i < NODES.length; i++) ids.push(i);
    els.empty.classList.remove('show');
    closePanel();
    document.getElementById('senses').innerHTML = '';
    els.searchBox.value = '';
    if (!ids.length) { setCountLabel(0, 0); return; }
    renderFromSeeds('', ids, 0);
    currentHops = 1; setHopButtons(0);
  }
  document.getElementById('hopAll').addEventListener('click', function(){ if (dataReady) showAll(); });
  // Titles that start with the query first, then titles that merely contain it.
  function __notesFuzzy(w){
    var pre = [], mid = [];
    WORDS.forEach(function(ids, k){
      var at = k.indexOf(w);
      if (at === 0) pre.push(ids[0]); else if (at > 0) mid.push(ids[0]);
    });
    var out = pre.concat(mid).slice(0, 12);
    return out.length ? out : null;
  }

""".trimIndent().let { "$it\n\n" }

    /** [html] with every [replacements] entry applied, or null if any anchor is not found exactly once. */
    fun apply(html: String, replacements: List<Pair<String, String>>): String? {
        var out = html
        for ((old, new) in replacements) {
            val first = out.indexOf(old)
            if (first < 0 || out.indexOf(old, first + 1) >= 0) return null
            out = out.substring(0, first) + new + out.substring(first + old.length)
        }
        return out
    }
}

/**
 * Drives the shared `word-graph` page (shared-libraries/word-graph/assets/graph.html) with NOTES data.
 *
 * The page cannot be used unmodified for notes: its panel/legend/placeholder are worded for WordNet, it has
 * no "open this node in the host" affordance, it only knows `a-z` gloss shards, its landing view is empty
 * without a `?word=`, and it only offers an ego-network (no whole-graph view). Rather than fork the page
 * (719 lines that would then drift from the library) or vendor another graph library, [patch] applies a
 * short list of EXACT-STRING replacements to the library's own `graph.html` at serve time. The vendored
 * `g6.min.js`, the layout, the styling, the data loader, the ego-network BFS and the panel all stay the
 * library's. Each replacement must match exactly once, otherwise [patch] returns null and the host falls back
 * to the unmodified page (ego-network by `?word=`, no Open-note button) instead of serving a half-patched one;
 * NotesGraphPageTest pins every anchor against the vendored file so a library update that moves one fails a
 * test, not a user.
 *
 * The wording is Notes'; the behaviour half lives in [GraphPagePatches], shared with [AnalyticsGraphPage].
 */
object NotesGraphPage {

    /** What the page SAYS, as notes use it. */
    private val WORDING: List<Pair<String, String>> = listOf(
        // ── wording ──
        "<title>Word Graph</title>" to "<title>Notes Graph</title>",
        "placeholder=\"Look up a word…\"" to "placeholder=\"Find a note by title…\"",
        "<div id=\"loading\">Loading word graph…</div>" to "<div id=\"loading\">Loading notes graph…</div>",
        "No graph data for this word." to "No note with that title.",
        "No definition on file for this entry." to "No text in this note yet.",
        "Re-centre the graph here" to "Focus the graph here",
        // legend: node kinds and relations as notes use them
        "<h4>Part of speech</h4>" to "<h4>Node</h4>",
        "</span>noun</div>" to "</span>note</div>",
        "</span>verb</div>" to "</span>shared tag</div>",
        "</span>adjective</div>" to "</span>not written yet</div>",
        "      <div class=\"row\"><span class=\"sw\" style=\"background:#F687B3;border-radius:50%\"></span>adverb</div>\n" to "",
        "</span>hypernym (is-a)</div>" to "</span>[[link]]</div>",
        "</span>similar</div>" to "</span>has the tag</div>",
        "</span>meronym (part-of)</div>" to "</span>split from</div>",
        "label:'noun'," to "label:'note',",
        "label:'verb'," to "label:'tag',",
        "label:'adjective'," to "label:'not written yet',",
    )

    /** `old -> new`, each `old` occurring exactly once in graph.html. */
    internal val REPLACEMENTS: List<Pair<String, String>> = WORDING +
        GraphPagePatches.behaviour("ClackpadNotes", "Open note", "n.pos === 'a' ? 'Write this note' : 'Open note'", "n.pos === 'v'")

    /** [html] (the library's graph.html) with every [REPLACEMENTS] entry applied, or null if any anchor is not found exactly once. */
    fun patch(html: String): String? = GraphPagePatches.apply(html, REPLACEMENTS)
}

/**
 * The fake hosts the shared word-graph page loads from (shared-libraries/word-graph/README.md, "The host
 * contract"), answered from memory/assets with no WebView in sight so it is unit-testable. [NotesGraphActivity] and
 * [AnalyticsGraphActivity] wrap each [Reply] in a `WebResourceResponse`.
 *
 *  - `notes.wordgraph.local/index.html`  the (patched) page
 *  - `graph.wordgraph.local/{nodes,edges,words}.tsv`  the [WordGraphFeed], NOT the WordNet files
 *  - `vendor.wordgraph.local/g6.min.js`  the library's vendored G6, from assets
 *  - `dict.wordgraph.local/defs/{a-z,_}.txt`  gloss shards (note excerpts / word statistics), bucketed by the label's first letter
 *
 * Every response — 404s included — carries `Access-Control-Allow-Origin: *` (the page `fetch()`es across
 * fake origins), and a bad path under one of OUR hosts answers 404, never null (null means "let the WebView do
 * a real DNS lookup for a .local name"). A host that is not ours returns null.
 */
class NotesGraphHost(
    private val data: WordGraphFeed,
    private val pageHtml: String,
    private val openAsset: (String) -> InputStream?,
) {
    class Reply(
        val status: Int,
        val mime: String,
        val headers: Map<String, String>,
        private val open: () -> InputStream,
    ) {
        fun stream(): InputStream = open()
        val reason: String get() = if (status == 200) "OK" else "Not Found"
    }

    companion object {
        const val PAGE_HOST = "notes.wordgraph.local"
        const val GRAPH_HOST = "graph.wordgraph.local"
        const val VENDOR_HOST = "vendor.wordgraph.local"
        const val DICT_HOST = "dict.wordgraph.local"
        private val OURS = setOf(PAGE_HOST, GRAPH_HOST, VENDOR_HOST, DICT_HOST)
        val CORS = mapOf("Access-Control-Allow-Origin" to "*")

        fun pageUrl(focusLabel: String?): String =
            "https://$PAGE_HOST/index.html" + if (focusLabel.isNullOrEmpty()) "?all=1" else "?word=" + android.net.Uri.encode(focusLabel)
    }

    private fun bytes(mime: String, text: String) =
        Reply(200, mime, CORS) { ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)) }

    private fun notFound() = Reply(404, "text/plain", CORS) { ByteArrayInputStream(ByteArray(0)) }

    /** The answer for `https://[host][path]`, or null when [host] is not one of the fake hosts. */
    fun respond(host: String?, path: String?): Reply? {
        if (host == null || host !in OURS) return null
        val p = path ?: return notFound()
        return when (host) {
            PAGE_HOST -> if (p == "/index.html" || p == "/") bytes("text/html", pageHtml) else notFound()
            GRAPH_HOST -> when (p) {
                "/nodes.tsv" -> bytes("text/plain", data.nodesTsv)
                "/edges.tsv" -> bytes("text/plain", data.edgesTsv)
                "/words.tsv" -> bytes("text/plain", data.wordsTsv)
                else -> notFound()
            }
            VENDOR_HOST ->
                if (p == "/g6.min.js") {
                    // Probe now so a missing asset is a 404, not an empty 200 the page would choke on.
                    val probe = openAsset("vendor/g6.min.js")
                    if (probe == null) notFound() else { probe.close(); Reply(200, "application/javascript", CORS) { openAsset("vendor/g6.min.js") ?: ByteArrayInputStream(ByteArray(0)) } }
                } else notFound()
            else -> { // DICT_HOST
                if (!p.startsWith("/defs/") || !p.endsWith(".txt")) return notFound()
                val letter = p.removePrefix("/defs/").removeSuffix(".txt")
                if (letter.length != 1 || !NotesGraphData.validShard(letter[0])) return notFound()
                bytes("text/plain", data.glossShard(letter[0]))
            }
        }
    }
}
