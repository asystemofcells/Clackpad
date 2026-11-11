package xyz.mdhv.clackpad

/**
 * The Dictionary's "Map" screen: the shared `word-graph` page (shared-libraries/word-graph/assets/graph.html) with a
 * serve-time polish patch, same mechanism as [NotesGraphPage] / [GraphPagePatches] (EXACT anchors, each occurring once,
 * [patch] refuses with null otherwise and [GraphActivity] then serves the library's page unchanged). The library file is
 * never edited; DictionaryGraphPageTest pins every anchor against the vendored copy.
 *
 * What it fixes, all of it layout and legibility (no behaviour of the page changes):
 *  - the graph stays hidden until the layout has settled and been fitted (no stray first-frame node at the corner) and is
 *    re-fitted with padding, centred, on every layout and on resize;
 *  - labels are unambiguous (two nodes called "harbor" read "harbor (n)" / "harbor (v)"), and only the busiest ~14 are
 *    drawn until a node is hovered or tapped, so a 2-hop picture is not a wall of overlapping text;
 *  - a tighter force layout with a pull to the centre, so 2 hops is compact instead of long edges across empty space;
 *  - the permanent legend is a small "Key" button that expands on tap;
 *  - the toolbar is one row (word, a joined 1/2 hop segmented control, a quiet node count) and the sense pills are one
 *    scrollable row with a fade at the edge instead of a hard clip.
 */
object DictionaryGraphPage {

    private val CSS = """
#graphContainer{transition:opacity .18s ease-out;}
#graphContainer.pending{opacity:0;}
header{padding:8px 10px;gap:6px;}
#searchWrap{padding:6px 12px;}
#searchBox{font-size:16px;font-weight:600;}
.hopBtn{border-radius:0;margin-left:-6px;padding:7px 11px;min-height:34px;}
#hop1{border-radius:14px 0 0 14px;margin-left:0;}
.hopBtn:last-of-type{border-radius:0 14px 14px 0;}
#countLabel{font-size:10.5px;color:#6a6a80;opacity:.8;padding-left:0;}
@media (max-width:520px){ #countLabel{display:none} }
#senses{padding:6px 28px 6px 10px;-webkit-mask-image:linear-gradient(90deg,#000 calc(100% - 28px),transparent);mask-image:linear-gradient(90deg,#000 calc(100% - 28px),transparent);}
#senses .sense{padding:6px 12px;}
#legend{display:none;bottom:48px;}
#legend.open{display:block;}
#legendToggle{display:block;bottom:10px;min-height:32px;}
"""

    private val LABELS_JS = """
  // ── host polish (DictionaryGraphPage.kt): unambiguous labels, at most LABEL_CAP drawn, settled-then-fitted ──
  var LABEL_CAP = 10;
  var __POS_ABBR = { n:'n', v:'v', a:'adj', r:'adv' };
  function __posAbbr(p){ return __POS_ABBR[p] || p || ''; }
  // a sense pill reads "seaport (n)"; senses that still read alike are numbered, as their graph labels are
  function __pillLabel(seeds, i, word){
    function base(id){ var m = NODES[id] || {}; return (m.lemma || word) + ' (' + __posAbbr(m.pos) + ')'; }
    var t = base(seeds[i]), k = 0, tot = 0;
    seeds.forEach(function(id, j){ if (base(id) === t) { tot++; if (j <= i) k++; } });
    return tot > 1 ? t + ' ' + k : t;
  }
  function __labelPlan(net, seedSet){
    var deg = new Map(), count = new Map(), text = new Map(), show = new Set(), taken = new Map();
    net.nodeIds.forEach(function(id){ deg.set(id, 0); var l = (NODES[id] || {}).lemma; count.set(l, (count.get(l) || 0) + 1); });
    net.edges.forEach(function(e){ deg.set(e.a, (deg.get(e.a) || 0) + 1); deg.set(e.b, (deg.get(e.b) || 0) + 1); });
    net.nodeIds.forEach(function(id){
      var n = NODES[id] || { lemma: '?', pos: 'n' };
      var t = n.lemma;
      if (count.get(n.lemma) > 1) {
        t = n.lemma + ' (' + __posAbbr(n.pos) + ')';
        taken.set(t, (taken.get(t) || 0) + 1);
      }
      text.set(id, t);
    });
    // senses that still read the same ("harbor (v)" x4) are numbered, so no two labels are alike
    var seenT = new Map();
    net.nodeIds.forEach(function(id){
      var t = text.get(id);
      if (taken.get(t) > 1) { var k = (seenT.get(t) || 0) + 1; seenT.set(t, k); text.set(id, t + ' ' + k); }
    });
    var ranked = net.nodeIds.slice().sort(function(a, b){
      return ((seedSet.has(b) ? 1e6 : 0) + deg.get(b)) - ((seedSet.has(a) ? 1e6 : 0) + deg.get(a));
    });
    ranked.slice(0, LABEL_CAP).forEach(function(id){ show.add(id); });
    return { text: text, show: show };
  }
  var __graphBox = document.getElementById('graphContainer');
  function __hideGraph(){ __graphBox.classList.add('pending'); }
  function __revealGraph(){ __graphBox.classList.remove('pending'); }
  var __legend = document.getElementById('legend'), __legendBtn = document.getElementById('legendToggle');
  __legendBtn.addEventListener('click', function(){
    var on = __legend.classList.toggle('open');
    __legendBtn.textContent = on ? 'Hide key' : 'Key';
  });
  window.addEventListener('resize', function(){ if (graph) scheduleFit(graph); });
"""

    /** `old -> new`, each `old` occurring exactly once in graph.html. */
    internal val REPLACEMENTS: List<Pair<String, String>> = listOf(
        // CSS: toolbar, sense pills, legend button, the pending (hidden) state
        "#senses .sense .pos{opacity:.55;margin-left:5px;}" to "#senses .sense .pos{opacity:.55;margin-left:5px;}\n$CSS",
        // the legend is a button until tapped
        "    <div id=\"legend\">" to "    <button id=\"legendToggle\">Key</button>\n    <div id=\"legend\">",
        // labels: a plan per render (unambiguous text, a capped set drawn), the helpers, the legend toggle
        "  function buildG6Data(net, seedSet){\n    var nodes = net.nodeIds.map(function(id){" to
            "$LABELS_JS\n  function buildG6Data(net, seedSet){\n    var __lab = __labelPlan(net, seedSet);\n    var nodes = net.nodeIds.map(function(id){",
        "data: { lemma: n.lemma, pos: n.pos, depth: net.depthOf.get(id)," to
            "data: { label: __lab.text.get(id), showLabel: __lab.show.has(id), lemma: n.lemma, pos: n.pos, depth: net.depthOf.get(id),",
        "labelText: function(d){ return d.data.lemma; }," to
            "labelText: function(d){ return d.data.label || d.data.lemma; },\n          labelOpacity: function(d){ return d.data.showLabel === false ? 0 : 1; },\n          labelMaxWidth: 96, labelWordWrap: true,",
        // a hidden label shows on hover/selection
        "active: { lineWidth: 3 },\n          inactive: { opacity: 0.2 }" to "active: { lineWidth: 3, labelOpacity: 1 },\n          inactive: { opacity: 0.2 }",
        "selected: { lineWidth: 4," to "selected: { labelOpacity: 1, lineWidth: 4,",
        "size: function(d){ return d.data.isSeed ? 34 : 22; }," to "size: function(d){ return d.data.isSeed ? 30 : 20; },",
        // sense pills: "seaport (n)" with a tooltip, instead of the part of speech as a faint suffix that reads like a duplicate
        "el.innerHTML = (n.lemma || word) + '<span class=\"pos\">' + (n.pos || '') + '</span>';" to
            "el.textContent = __pillLabel(seeds, i, word);",
        // framing: padding, so a node and its label are never against the edge
        "      autoFit: 'view',\n" to "      autoFit: 'view',\n      padding: [30, 28, 52, 28],\n",
        // a tighter layout with a pull to the centre (v5 d3-force option names, beside the legacy ones)
        "        linkDistance: 60,\n        nodeStrength: -55,\n        preventOverlap: true,\n        nodeSize: 26,\n        collide: { radius: 24 }," to
            "        linkDistance: 50,\n        nodeStrength: -70,\n        preventOverlap: true,\n        nodeSize: 26,\n" +
            "        link: { distance: 50, strength: 0.9 },\n        manyBody: { strength: -70 },\n" +
            "        x: { strength: 0.08 },\n        y: { strength: 0.08 },\n        collide: { radius: 24, strength: 0.9 },",
        // hidden until settled: render() hides the graph, the fit loop reveals it on its 4th pass and keeps fitting.
        // A fresh Graph per render: re-using one leaves nodes of the new data at the origin (a lone node at the top-left
        // with every edge running to it) while the old force simulation is still ticking.
        "    var g = ensureGraph();\n    g.setData(data);" to
            "    if (graph) { try { graph.destroy(); } catch (e) {} graph = null; }\n    __hideGraph();\n    var g = ensureGraph();\n    g.setData(data);",
        "      g.fitView().then(function(){" to "      g.fitView({ when: 'always' }).then(function(){",
        "      ticks++;\n      if (ticks >= 26) { clearInterval(fitTimer); fitTimer = null; }\n    }, 250);" to
            "      ticks++;\n      if (ticks === 4) __revealGraph();\n      if (ticks >= 44) { __revealGraph(); clearInterval(fitTimer); fitTimer = null; }\n    }, 150);",
    )

    /** [html] (the library's graph.html) with every [REPLACEMENTS] entry applied, or null if any anchor is not found exactly once. */
    fun patch(html: String): String? = GraphPagePatches.apply(html, REPLACEMENTS)
}
