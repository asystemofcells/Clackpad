# Glide typing benchmark

This benchmark measures how accurately the keyboard turns a glide (swipe) stroke into the intended word. The traces are synthetic but realistic, they are played through the real portrait board, and they are decoded against the real dictionary. Everything is seeded, so a run is reproducible to the item, and two decoders can be compared on identical strokes.

> **Read every number here as synthetic-only.** All the accuracy figures below come from strokes made by `GlideTraceSynth`, which was written alongside the decoder it tests, so the two share modelling assumptions (Gaussian key landing, Catmull-Rom corner cutting, dwell or loop on a doubled letter). The test and dev splits keep words, seeds and ambiguous pairs apart, but not those assumptions. **No real recorded traces have been evaluated yet**, so these numbers do not show "GBoard-level" accuracy. The trustworthy signal is the *paired difference* between two decoders on identical strokes; the absolute levels are indicative. The weak spots, even on the synth, are short words (2 letters 48% top-1, 3 letters 52%), dict-only words (40%), and the pooled set (78%). Before quoting an absolute level, evaluate a held-out set of real traces: a few hundred strokes recorded through the existing capture, or a licensed public swipe dataset (the glide-sota brief names "How we swipe", Leiva et al. 2021). That has not been done.

- Code:
  - `clackpad/app/src/test/kotlin/xyz/mdhv/clackpad/GlideTraceSynth.kt` (trace model)
  - `GlideBench.kt` (sampler, capture driver, decoder interface, metrics)
  - `GlideBenchTest.kt` (the runs)
- The new decoder: `clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/GlideBeamDecoder.kt` (see "New decoder" below)
- Baseline per-item results: `scripts/glide_bench/baseline/`; the new decoder's: `scripts/glide_bench/beam/`
- Paired comparison: `scripts/glide_bench/compare.py`
- Design background: the glide-sota brief, section 3.

## How to run

The smoke test always runs with the normal unit tests. It takes a few seconds and uses 40 items.

The full bench is skipped unless `glide.bench=1` is set as a system property, or `GLIDE_BENCH=1` as an environment variable. The full bench takes about 3 s per decoder per noise level on a desktop JVM.

```
# any JUnit runner over the unit-test classpath, from clackpad/app:
GLIDE_BENCH=1 <runner> xyz.mdhv.clackpad.GlideBenchTest
#   GLIDE_BENCH_NOISE=1.0,0.8,1.3   noise levels (default)
#   GLIDE_BENCH_SCALE=1.0           multiplies the set sizes
#   GLIDE_BENCH_OUT=build/glide-bench
```

Each (decoder, noise) pair writes two files:

- `<decoder>-noise<x>.md`: the tables below.
- `<decoder>-noise<x>.per_item.jsonl.gz`: one record per item, in the `scripts/prediction_bench/paired.py` shape.

To compare a new decoder against the baseline on the same items, with a word-level bootstrap of the paired difference:

```
python3 scripts/glide_bench/compare.py scripts/glide_bench/baseline/A-legacy-noise1.0.per_item.jsonl.gz build/glide-bench/<new>-noise1.0.per_item.jsonl.gz
```

## Method

### Pipeline

```
word + LM context --GlideTraceSynth--> timed finger samples (design units, ms)
   --real NativeKeyboardView, real MotionEvents--> visited keys + raw path
   --GlideBenchDecoder--> ranked candidates --> metrics
```

### Board

The board is the real portrait `NativeKeyboardView` with default prefs, laid out at 1637 px, so design units equal pixels. Key geometry comes from `letterKeyRectForTest`:

- key 151 x 134 units;
- centre pitch 165 units within a row and 160 units between rows.

### Capture

Capture is the production code path, not a replica. Each trace is dispatched as:

- an `ACTION_DOWN` at the first sample;
- one `ACTION_MOVE` per 60 Hz display frame, with the frame's earlier samples as batched history, which is how Android delivers a 90/120 Hz digitiser;
- an `ACTION_UP` at the last sample.

`visited` is whatever `glideSample` / `noteGlideVisit` / `nearestGlideLetter` derive from the trace, and is never taken from the spelling. If the capture does not fire `onGlide`, the item counts as a miss for every metric. That happens when the stroke starts on a non-letter key or fails the deliberateness gate in `tryFireGlide`.

### Trace model (`GlideTraceSynth`)

The simulation has 20 users (`profile(id)`, a pure function of the id). Each user has:

- a systematic offset N(0, 0.1) key per axis;
- a speed of U(1.5, 4) key widths per 100 ms;
- a per-key spread of sigma_x U(0.20, 0.35) kw and sigma_y U(0.15, 0.30) kh;
- a corner-cutting strength kappa of U(0.2, 0.6);
- a digitiser rate of 60, 90 or 120 Hz.

Each item uses user `idx % 20`. A trace is built as follows:

- **Targets.** Each letter's target is its key centre, plus the user offset, plus N(0, sigma_key). The first and last letters get an extra N(0, 0.1 kw). Consecutive repeats of a letter share one target.
- **Path.** The path is a centripetal Catmull-Rom spline through the targets. Each interior target is first pulled toward its neighbours' chord by kappa/2, capped at 0.3 kw. This is corner cutting, after the CLC model.
- **Double letters.** A double letter does nothing 60% of the time. Otherwise it is a dwell of 80-150 ms (25%) or a 0.15 kw loop (15%).
- **End overshoot.** With p = 0.15 the stroke overshoots the end by 0.3-0.6 kw, and half of those hook back.
- **Kinematics.** Speed follows the 2/3 power law, v ∝ r^(1/3), saturating at a radius of curvature of 1 kw or more. There are bell-shaped ramps over the first and last 0.7 kw. Corners sharper than 60 degrees pause for 40-120 ms with p = 0.25.
- **Tremor and drift.** A 2-D Ornstein-Uhlenbeck tremor (sigma 0.04 kw, tau 40 ms) is added. With p = 0.1 there is landing drift on the first 1-3 samples.
- **Thinning.** With p = 0.3 the samples are thinned 2-3x.
- **Clamping.** Samples are clamped to the screen at the sides and bottom.
- **Noise scale.** The noise scale multiplies every spatial noise source together: offset, spread, endpoint jitter, tremor and drift. Each noise level reuses the same random draws, so the 0.8x, 1.0x and 1.3x columns are paired.

Realism check at 1.0x over the 2000 items:

| statistic | p10 | p50 | p90 |
|---|---:|---:|---:|
| stroke duration (ms) | 227 | 590 | 1492 |
| path length / ideal (centre-to-centre) length | 0.87 | 0.97 | 1.10 |

The effective sample rate after thinning is 90 Hz (p50).

These figures are plausible next to published swipe datasets. A distribution check against the "How we swipe" data is still to do, and depends on its licence.

### Items

All items come from the bundled assets with fixed seeds. No external corpus is needed.

- **natural** (600 items): token-weighted by the n-gram model's unigram probability, exp(-q1/12), over the 50k model words.
  - Half are a follower of their own context, drawn geometrically from the model's top-200 followers. These are the *in-context* items.
  - The other half are a context-free unigram draw.
- **stratified** (1200 items): 60 items in each cell of a grid.
  - Frequency band, by LM rank: 1-1k / 1k-10k / 10k-50k / dict-only, where dict-only means a dictionary word outside the 50k model.
  - Length band: 2 / 3 / 4-5 / 6-8 / 9+.
  - Within a cell, words are weighted by unigram probability. Dict-only words are weighted by 1/(dictionary line).
- **ambiguous** (200 items): both members of 100 gesture-ambiguous pairs.
  - A pair is two of the top 15k model words whose ideal 32-point templates on this board are within 0.3 kw of each other on average.
  - Pairs are ordered by how common the rarer member is. The first pairs are or/our, to/too, is/its, of/off, will/still, way/say, the/three, might/night, love/live, day/easy, found/round, for/four, ...

Every item carries a 0-3 word context, sampled as a Markov chain from the model's own followers. Both the text and its `NgramModel.contextOf` ids are passed to the decoder. A valid target is in the dictionary, has 2 or more letters, and uses only a-z plus an apostrophe or hyphen.

### Decoder interface

```kotlin
interface GlideBenchDecoder {
    val name: String
    fun decode(input: GlideBenchInput): List<String>      // ranked; timed
    fun candidates(input: GlideBenchInput): List<String>  // full scored list, for recall
}
// GlideBenchInput: xs, ys, times (ms), visited, path, centers, keyWidth, contextText, contextIds
```

### Metrics

- **captured**: the production capture fired `onGlide`.
- **ends ok**: the captured `visited` starts on the word's first letter and ends on its last.
- **top-1 / top-3 / top-4**: the target is at that rank or better. The strip shows 3 candidates and the ribbon holds 4.
- **MRR**: mean reciprocal rank.
- **cand. recall**: the target is anywhere in the decoder's full scored list. This is the ceiling that ranking alone can reach.
- **latency**: JVM wall time of `decode` after a 100-stroke warm-up. These are desktop figures; expect a mid-range phone to be 3-5x slower.
- **95% CI**: the normal-approximation half-width of top-1. Use `compare.py` for differences between runs.

## Baseline: (A) current `GlideDecoder`

The decoder is configured exactly as `NativeTypingEngine.onGlide` configures it:

- a new decoder per stroke;
- `activeWords` = `baseWords` = the bundled dictionary;
- the cached first+last `wordIndex` and `wordRank`;
- no context and no words2.

### Headline

| noise | slice | n | captured % | ends ok % | top-1 % | 95% CI +- | top-3 % | top-4 % | MRR | cand. recall % |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 0.8x | natural (token-weighted) | 600 | 99.8 | 91.2 | 77.2 | 3.4 | 80.5 | 80.7 | 0.788 | 80.8 |
| 0.8x | stratified (macro) | 1200 | 98.8 | 89.2 | 48.8 | 2.8 | 54.2 | 54.4 | 0.513 | 55.2 |
| 0.8x | ambiguous pairs | 200 | 99.5 | 84.0 | 62.0 | 6.7 | 71.0 | 71.0 | 0.663 | 71.0 |
| 0.8x | all items (pooled) | 2000 | 99.2 | 89.3 | 58.6 | 2.2 | 63.7 | 63.9 | 0.611 | 64.5 |
| **1.0x** | **natural (token-weighted)** | 600 | 99.5 | 80.5 | **61.0** | 3.9 | 64.8 | 65.0 | 0.629 | 65.3 |
| **1.0x** | **stratified (macro)** | 1200 | 98.1 | 75.0 | **36.8** | 2.7 | 41.4 | 41.6 | 0.389 | 42.3 |
| **1.0x** | **ambiguous pairs** | 200 | 99.0 | 69.0 | **44.5** | 6.9 | 52.0 | 52.5 | 0.481 | 52.5 |
| **1.0x** | **all items (pooled)** | 2000 | 98.6 | 76.1 | **44.9** | 2.2 | 49.5 | 49.7 | 0.470 | 50.2 |
| 1.3x | natural (token-weighted) | 600 | 98.7 | 60.8 | 41.7 | 3.9 | 44.2 | 44.2 | 0.428 | 44.3 |
| 1.3x | stratified (macro) | 1200 | 95.4 | 53.5 | 23.4 | 2.4 | 26.1 | 26.1 | 0.247 | 26.8 |
| 1.3x | ambiguous pairs | 200 | 96.5 | 48.5 | 25.5 | 6.0 | 32.0 | 32.5 | 0.286 | 33.0 |
| 1.3x | all items (pooled) | 2000 | 96.5 | 55.2 | 29.1 | 2.0 | 32.1 | 32.2 | 0.305 | 32.7 |
| 0.0x (clean reference) | natural | 600 | 100.0 | 99.3 | 93.8 | 1.9 | 97.8 | 97.8 | 0.958 | 97.8 |
| 0.0x (clean reference) | stratified (macro) | 1200 | 99.3 | 98.9 | 72.2 | 2.5 | 77.3 | 77.7 | 0.747 | 78.1 |
| 0.0x (clean reference) | ambiguous pairs | 200 | 100.0 | 97.5 | 87.0 | 4.7 | 96.5 | 96.5 | 0.918 | 96.5 |

Latency (JVM) at 1.0x: p50 0.13 ms, p95 0.95 ms, p99 4.65 ms over 1972 decodes. The 0.8x and 1.3x runs are similar: p95 is under 1 ms and the maximum is at most 30 ms.

### Detail at 1.0x

| slice | n | captured % | ends ok % | top-1 % | 95% CI +- | top-3 % | top-4 % | MRR | cand. recall % |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| natural, in-context targets | 315 | 100.0 | 80.3 | 64.4 | 5.3 | 67.6 | 67.9 | 0.660 | 67.9 |
| stratified freq 1-1k | 300 | 99.0 | 72.7 | 51.0 | 5.7 | 53.0 | 53.0 | 0.519 | 53.0 |
| stratified freq 1k-10k | 300 | 100.0 | 78.3 | 44.7 | 5.6 | 50.3 | 50.3 | 0.473 | 50.3 |
| stratified freq 10k-50k | 300 | 97.7 | 75.7 | 28.3 | 5.1 | 34.7 | 35.3 | 0.313 | 36.3 |
| stratified freq dict-only | 300 | 95.7 | 73.3 | 23.3 | 4.8 | 27.7 | 27.7 | 0.252 | 29.3 |
| stratified len 2 | 240 | 93.8 | 75.8 | 29.2 | 5.8 | 32.1 | 32.1 | 0.306 | 32.1 |
| stratified len 3 | 240 | 98.3 | 76.7 | 37.1 | 6.1 | 40.8 | 40.8 | 0.387 | 41.3 |
| stratified len 4-5 | 240 | 99.2 | 75.0 | 45.0 | 6.3 | 54.2 | 54.6 | 0.491 | 55.4 |
| stratified len 6-8 | 240 | 99.6 | 74.2 | 40.8 | 6.2 | 45.0 | 45.4 | 0.427 | 47.1 |
| stratified len 9+ | 240 | 99.6 | 73.3 | 32.1 | 5.9 | 35.0 | 35.0 | 0.335 | 35.4 |
| double-letter words (all sets) | 255 | 96.5 | 74.1 | 39.6 | 6.0 | 47.1 | 47.5 | 0.432 | 48.6 |
| apostrophe/hyphen words (all sets) | 38 | 97.4 | 78.9 | 39.5 | 15.5 | 60.5 | 60.5 | 0.487 | 60.5 |
| traces with overshoot | 315 | 99.4 | 67.0 | 43.8 | 5.5 | 46.3 | 46.3 | 0.449 | 47.3 |
| thinned traces | 595 | 98.7 | 77.6 | 42.2 | 4.0 | 47.4 | 47.4 | 0.446 | 48.2 |

Stratified top-1 % at 1.0x, with top-4 % in brackets, by frequency band (rows) and length band (columns):

| freq \ len | 2 | 3 | 4-5 | 6-8 | 9+ |
|---|---:|---:|---:|---:|---:|
| 1-1k | 71.7 (75.0) | 60.0 (60.0) | 45.0 (50.0) | 45.0 (45.0) | 33.3 (35.0) |
| 1k-10k | 36.7 (45.0) | 60.0 (68.3) | 51.7 (56.7) | 40.0 (45.0) | 35.0 (36.7) |
| 10k-50k | 8.3 (8.3) | 21.7 (26.7) | 40.0 (55.0) | 36.7 (45.0) | 35.0 (41.7) |
| dict-only | 0.0 (0.0) | 6.7 (8.3) | 43.3 (56.7) | 41.7 (46.7) | 25.0 (26.7) |

The dict-only 2- and 3-letter cells are low by design. Those cells are mostly junk ("rh", "xp", "lg"), and the decoder's short-token hygiene gate (`SHORT_WORDS_2`, `SHORT3_MAX_RANK`) deliberately refuses them.

### What the baseline says

1. **Candidate generation is the bottleneck, not ranking.** At 1.0x, candidate recall is 50.2% and top-1 is 44.9%. The target is simply not among the scored words in half of all strokes, so no reweighting of the current score can fix this.
2. **The start/end-key gate is effectively exact on the real board.**
   - `GlideDecoder`'s `near()` admits a neighbouring key when its centre is within `keyWidth * 1.0`. The key width is 151, but the centre pitch is 165 within a row and 160 between rows, so no neighbour ever qualifies.
   - A stroke whose capture starts or ends one key off is therefore unrecoverable. At 1.0x, "ends ok" is 76.1%, about the recall ceiling.
   - Typical misses: me, it, you, your, how, are, body and company all decode to nothing at all. Others decode to a wrong word: what->west, thanks->tanks, there->the.
3. **Accuracy falls with word length past 4-5 letters.** This holds even for common words: 1-1k at 9+ letters gets 33% top-1. The 0.6 coverage gate against the collapsed visited sequence and the fixed-24-point shape cost both degrade on long, corner-cut strokes.
4. **No LM context is used.** In-context targets, 64.4%, do only a little better than natural targets overall, 61.0%. That gap reflects word frequency, not context. Ambiguous pairs such as of/off, is/its and to/too are decided by the frequency prior alone.
5. **Latency is not a constraint.** p95 is under 1 ms on the JVM, which leaves a large budget (about 20 ms on device) for a beam decoder.
6. **Noise sensitivity is steep.** Natural top-1 is 77.2% at 0.8x, 61.0% at 1.0x and 41.7% at 1.3x, against 93.8% on clean strokes.

### Caveats

- The trace model follows the brief's parameters. Its absolute difficulty is a guess until the realism check against real swipe data is done. Treat comparisons between decoders on identical traces as the reliable signal, and absolute levels as indicative.
- Only the portrait QWERTY board is measured. Landscape and Katli boards would reuse the same synthesiser through their own views.
- Latency is measured on the JVM, not on a phone.

## New decoder: (B) `GlideBeamDecoder`

`clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/GlideBeamDecoder.kt` is a new, pure-JVM decoder beside `GlideDecoder`. `GlideDecoder` stays as the byte-for-byte keyboard.html port that `GlideDecoderTest` and `tests/glide-decode.test.js` pin, and neither file changed. Step 2 does not wire B into `NativeTypingEngine.onGlide`; that plumbing (timestamps, context ids, a pref switch) is step 3. Unit tests: `GlideBeamDecoderTest`.

### How it works

It follows section 2 of the glide-sota brief. Analytic Gaussian key likelihoods stand in for Gboard's LSTM frame posteriors, and the search is a lexicon-constrained token-passing beam with LM fusion, as in Gboard.

1. **Preprocess.** The raw points are converted to key-width units and duplicates are dropped, keeping how long a finger was held. The path is resampled by arc length to T frames, about one per 0.25 kw, with 16 <= T <= 80. The decoder ignores `visited`: the start/end gate that capped (A) at its ends-ok rate is gone.
   - With timestamps, a frame where the finger was held for at least 60 ms (and for more than 3x the stroke's pace) gets a DWELL cue.
   - A small closed loop (the path comes back within 0.2 kw after 0.5-1.6 kw of arc) gets a LOOP cue.
   - Both cues only cheapen a doubled letter. Timestamps are optional.
2. **Tables.**
   - EMISSION: `((dx/sx)^2 + (dy/sy)^2)/2` per frame and key.
   - SEGMENT: the squared distance of each frame from the straight segment between two key centres, stored as prefix sums per key pair and built lazily for the pairs the search touches. The frames between two aligned letters therefore cost O(1).
   - CHORD: the squared distance of the in-between frames from the line through the two aligned frames, O(1) from moment prefix sums. Unlike SEGMENT, a user's systematic offset costs nothing here. It measures the turns the word does not explain.
3. **Search.** A prefix trie over the glide forms of the word list (apostrophes and hyphens stripped; each terminal lists its surface words, so its/it's share a node). `GlideLexicon` builds it once per word-list identity and caches it (`GlideLexicon.prewarm` / `GlideLexicon.awaitFor`).
   - A token is (node, frame of its last letter, cost). Extending it aligns the next letter to the best two local minima of segment + chord + emission cost within a window that grows with the key distance.
   - A doubled letter may also take the same frame, for `dblCost`, minus `dblCue` times the dwell or loop cue there.
   - Each depth keeps the best 600 tokens, ranked by cost plus the subtree's best unigram prior (LM look-ahead). Duplicate (node, frame) tokens merge, and ideal-length bounds prune as the trie descends.
   - A terminal token becomes a FINAL. The frames after its last letter are charged as distance to that key, capped per frame, so an overshoot or hook is not evidence against the word.
4. **Rescore** the best 80 finals per surface word:
   `cost = spatial + 1.5 * shape(SHARK2, 32 points, normalised) + 3.5 * |ln length ratio| + 0.6 * |trace corners - ideal corners| + 1.0 * LM`
   - LM is `NgramModel.cost(ctx, id) / 12`, the new public accessor that mirrors `rank`'s backoff exactly. `scripts/prediction_bench/ngram_runtime.py` gained the same `cost` / `unigram_cost`, and `GlideBeamDecoderTest` pins three vectors from it.
   - A dictionary word the model lacks costs the rarest model word's cost + 1.5 + ln(1 + lines past 50k / 1000).
   - A personal word (index >= `baseCount`, i.e. user words, vernacular and packs, which `Autocorrect.applyDict` appends) never costs more than the model word of rank 3000. This fixes the old rank >= 118,708 saturation for this decoder path.
   - Hygiene is carried over from (A): a two-letter word must be in `SHORT_WORDS_2` or be a model word, and a three-letter word the model lacks must sit in the first 20,000 dictionary lines. Personal words always pass.

All per-stroke tables are scratch arrays owned by the decoder, reused across strokes; a stroke allocates only its result list. A decoder is single-threaded, and the lexicon is shared and read-only.

### Tuning protocol

The weights were tuned only on a **DEV split**: `GlideBenchTest.tune()` with `GLIDE_TUNE=1`.

- The dev split salts every item seed, so it draws different words, contexts and traces from the same distributions.
- It uses ambiguous pairs 101-200 instead of 1-100.
- Its strokes are synthesised and captured once, then every configuration decodes the identical inputs.
- The objective is the mean over the three sets of top-1 + 0.25 x top-3, at 1.0x.

The tuning was coordinate search, with ablations of configurations. It took about 15 rounds, and a failure dump after each round (every miss with its cost parts and an unpruned "forced" decode of the target) separated search errors from model errors. The fixes that came from it:

| change | why (from the failure dump) | dev objective |
|---|---|---:|
| first working version | | 0.974 |
| beam keeps top-B only (relative threshold 14 -> 40 nats), emission prune 6 -> 10, look-ahead 0.5 -> 1.0 | long words (something, especially, management) were pruned early: a stalled junk prefix looks cheaper than a correct one that has explained more frames | 0.998 |
| model two-letter words allowed (penalty tuned to 0) | the two-letter band's recall was 42% | 1.011 |
| corner-count channel, LM weight 1.0, length weight 3 | pass-through letters (or/our, for/four) and words that skip corners | 1.028 (scale 0.5) |
| key-segment sigma 0.45 -> 0.6 plus a chord channel, then a second coordinate round | a consistent user offset was charged once per frame along whole segments (in -> sp 41) | 1.013 -> 1.027 (scale 1.0) |
| tested and rejected | corner-cutting-aware emission (CLC pull toward the chord), separate end-letter emission scale, chord instead of the key segment | no gain |

Final dev numbers at 1.0x (scale 1.0, 2000 items): natural 90.2 / 96.0 (top-1 / top-3), stratified 71.2 / 83.6, ambiguous 78.0 / 96.0.

### Results on the TEST split

These are the same seeds and items as the baseline tables above, so A and B decode identical strokes.

| noise | slice | A top-1 | **B top-1** | A top-3 | **B top-3** | A top-4 | B top-4 | A recall | B recall |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0.8x | natural | 77.2 | **96.5** | 80.5 | **99.7** | 80.7 | 99.7 | 80.8 | 99.8 |
| 0.8x | stratified (macro) | 48.8 | **75.2** | 54.2 | **86.9** | 54.4 | 87.8 | 55.2 | 89.8 |
| 0.8x | ambiguous pairs | 62.0 | **79.0** | 71.0 | **96.5** | 71.0 | 97.5 | 71.0 | 99.5 |
| 0.8x | pooled | 58.6 | **82.0** | 63.7 | **91.7** | 63.9 | 92.4 | 64.5 | 93.8 |
| **1.0x** | **natural** | 61.0 | **94.0** | 64.8 | **98.3** | 65.0 | 98.5 | 65.3 | 99.3 |
| **1.0x** | natural, in-context targets | 64.4 | **96.5** | 67.6 | **99.0** | 67.9 | 99.4 | 67.9 | 99.7 |
| **1.0x** | **stratified (macro)** | 36.8 | **71.2** | 41.4 | **83.4** | 41.6 | 85.1 | 42.3 | 89.0 |
| **1.0x** | **ambiguous pairs** | 44.5 | **70.0** | 52.0 | **91.0** | 52.5 | 94.5 | 52.5 | 99.0 |
| **1.0x** | **pooled** | 44.9 | **78.0** | 49.5 | **88.6** | 49.7 | 90.1 | 50.2 | 93.1 |
| 1.3x | natural | 41.7 | **88.2** | 44.2 | **94.8** | 44.2 | 95.8 | 44.3 | 98.5 |
| 1.3x | stratified (macro) | 23.4 | **61.2** | 26.1 | **75.2** | 26.1 | 77.3 | 26.8 | 85.6 |
| 1.3x | ambiguous pairs | 25.5 | **60.5** | 32.0 | **79.0** | 32.5 | 81.5 | 33.0 | 96.0 |
| 1.3x | pooled | 29.1 | **69.2** | 32.1 | **81.5** | 32.2 | 83.3 | 32.7 | 90.5 |
| 0.0x (clean) | natural | 93.8 | **97.8** | 97.8 | **100.0** | 97.8 | 100.0 | 97.8 | 100.0 |
| 0.0x (clean) | stratified (macro) | 72.2 | **80.1** | 77.3 | **88.6** | 77.7 | 89.3 | 78.1 | 89.9 |
| 0.0x (clean) | ambiguous pairs | 87.0 | **91.0** | 96.5 | **100.0** | 96.5 | 100.0 | 96.5 | 100.0 |

Per band at 1.0x (stratified set; top-1 / top-3, %):

| band | A top-1 | **B top-1** | A top-3 | **B top-3** | B recall |
|---|---:|---:|---:|---:|---:|
| freq 1-1k | 51.0 | **91.7** | 53.0 | **97.0** | 99.0 |
| freq 1k-10k | 44.7 | **82.0** | 50.3 | **94.7** | 100.0 |
| freq 10k-50k | 28.3 | **71.7** | 34.7 | **89.7** | 97.3 |
| freq dict-only | 23.3 | **39.7** | 27.7 | **52.3** | 59.7 |
| len 2 | 29.2 | **48.3** | 32.1 | **64.6** | 72.1 |
| len 3 | 37.1 | **52.5** | 40.8 | **69.6** | 75.4 |
| len 4-5 | 45.0 | **72.9** | 54.2 | **88.3** | 98.8 |
| len 6-8 | 40.8 | **86.3** | 45.0 | **95.4** | 99.6 |
| len 9+ | 32.1 | **96.3** | 35.0 | **99.2** | 99.2 |
| double-letter words (all sets) | 39.6 | **72.2** | 47.1 | **85.5** | 93.7 |
| apostrophe/hyphen words (all sets) | 39.5 | **60.5** | 60.5 | **76.3** | 81.6 |
| traces with overshoot | 43.8 | **77.5** | 46.3 | **87.9** | 94.3 |
| thinned traces | 42.2 | **76.6** | 47.4 | **88.2** | 93.4 |

Stratified top-1 % at 1.0x for B (top-4 % in brackets):

| freq \ len | 2 | 3 | 4-5 | 6-8 | 9+ |
|---|---:|---:|---:|---:|---:|
| 1-1k | 78.3 (90.0) | 90.0 (100.0) | 95.0 (98.3) | 98.3 (100.0) | 96.7 (100.0) |
| 1k-10k | 63.3 (93.3) | 61.7 (95.0) | 91.7 (98.3) | 95.0 (98.3) | 98.3 (100.0) |
| 10k-50k | 51.7 (83.3) | 56.7 (91.7) | 66.7 (90.0) | 88.3 (96.7) | 95.0 (98.3) |
| dict-only | 0.0 (0.0) | 1.7 (5.0) | 38.3 (73.3) | 63.3 (91.7) | 95.0 (98.3) |

Paired differences B - A (`compare.py`, word-bootstrapped 95% CI), all 2000 items:

| noise | d top-1 | d top-3 | d top-4 | d recall |
|---|---|---|---|---|
| 0.8x | +23.4 (+20.8..+26.1) | +28.0 (+25.6..+30.5) | +28.4 (+26.1..+31.0) | +29.3 (+27.0..+31.8) |
| 1.0x | +33.1 (+30.4..+36.0) | +39.1 (+36.6..+42.0) | +40.4 (+38.0..+43.1) | +42.9 (+40.4..+45.7) |
| 1.3x | +40.1 (+37.3..+42.9) | +49.4 (+46.8..+52.0) | +51.1 (+48.5..+53.8) | +57.8 (+55.3..+60.5) |

At 1.0x every frequency band, length band, set and slice improves, with confidence intervals clear of zero (`compare.py` groups `freq:*`, `len:*`, `double`, `mark`). The one cell that does not improve is dict-only x 3 letters (6.7 -> 1.7). Those are junk three-letter entries ("rcc", "nsx", "cwc") that the hygiene gate refuses, and that is intended.

**Latency** (JVM, after warm-up, 1.0x): p50 0.98 ms, p95 2.26 ms, p99 2.87 ms, max 8.3 ms. The budget was p95 < 30 ms. Even at the brief's 3-5x phone factor, p95 stays under about 12 ms.

**Context ablation** (`GLIDE_BENCH_DECODERS=B0`: the same decoder with no context): the pooled result does not change (78.2 vs 78.0 top-1, paired d = -0.2, CI -1.1..+0.6). In-context natural targets gain about 1.6 points with context (94.9 -> 96.5), and the items whose context is unrelated to the word lose about the same. This is a property of the bench: every stratified and ambiguous item, and half of the natural ones, draws its context independently of its word. In real text the target always follows its context, so the bench understates what the LM context is worth.

Per-item files for B are in `scripts/glide_bench/beam/`.

### Against the targets

| target (1.0x) | result |
|---|---|
| clearly beat A on top-1 and top-3 overall and on every band | yes, see above |
| top-1 >= 90% | natural 94.0% (in-context 96.5%); pooled 78.0%, because the stratified and ambiguous sets are deliberately hard |
| top-3 >= 97% | natural 98.3%; ambiguous 91.0%; stratified 83.4% |
| p95 latency < 30 ms on the JVM | 2.3 ms |

### What is left (the failure dump at 1.0x)

- **Pass-through letters.** for/four, or/our, to/too, there/the, hangs/hands. A straight stroke over a letter is genuinely ambiguous in the trace model, which has no per-letter slowdown. Only the LM (and a dwell, for doubles) can decide.
- **Endpoint slips at high noise.** me -> new, is -> i'd, in -> i'm. The first or last letter landed a full key away. The alternatives the user wanted are usually in the top 3.
- **Dict-only and junk short words.** These are capped by the hygiene gate and the LM prior, by design.

### Production wiring: (W) the wired path

`NativeTypingEngine.onGlideStroke` decodes with `GlideBeamDecoder` by default:

- Both boards (portrait, katli and landscape) call `NativeKeyboardListener.onGlideStroke` with a `GlideStroke`. It holds the path, one MotionEvent time per path point (history included, relative to the first sample), every letter key's size and a LETTER key's width. Before, portrait passed `geometry.keyW` even on a custom grid, and landscape passed the first key of any kind. The old `onGlide` methods still fire through the interface defaults.
- The engine reads the text before the caret on the main thread, and turns it into n-gram context with `NgramModel.contextOf` on the suggestion thread.
- `GlideLexicon` caches the lexicon by dictionary identity. The build (118,708 words, about 266k trie nodes) runs on the lexicon's own low-priority daemon thread (`clackpad-glide-lexicon`), not on the `clackpad-suggest` executor. Each suggestion task only *starts* it (`GlideLexicon.prewarm`, about 0.1 ms) once its words are posted, so no keystroke's candidates wait for it. A glide decodes on the suggestion executor, so it must not wait without a bound either: every keystroke task queued behind it would wait too. It asks `GlideLexicon.awaitFor`, which waits at most 150 ms (`NativeTypingEngine.GLIDE_LEXICON_WAIT_MS`) and raises the build thread to normal priority while it waits. If the lexicon is still not ready (a cold start, or the first glide after a dictionary change), that one stroke is decoded with the legacy `GlideDecoder`. Its tables are cheaper to build, and the next glide after the build lands uses the beam decoder. A build that fails is not retried on every keystroke: retries back off from 2 s, doubling up to 5 min. `GlideLexicon.forList`, which blocks with no bound, is for tests and the bench only.
  - Build time, measured: 80-130 ms on the desktop JVM (`GlideWireTest`, cold 116-130 ms, warm 76-95 ms). It has **not** been measured on a device. At the brief's 3-5x phone factor, that is roughly 0.3-0.6 s on a mid-range phone. Before this fix that time ran on the suggestion thread, so the first keystrokes after a process start or a dictionary change waited for it. *(The step-3 text said "neither the strip nor the first glide waits for it". That held only for the one suggestion task that triggered the build, not for the keystrokes queued behind it.)*
- `GlideDecodeRouter` falls back to the legacy `GlideDecoder` when there is no lexicon yet, or when the beam decoder throws or finds nothing. It drops its cached beam decoder whenever the lexicon changes or is absent, so it never keeps a superseded lexicon alive.
- The `glide_legacy_decoder` boolean pref (no Settings row) forces the legacy decoder.

Bench decoder `W` is that production path, end to end. Each item's stroke goes through the real view capture. The view's own `GlideStroke`, with its event times, goes into a real `NativeTypingEngine` whose field holds the item's context text. The ranked list is the committed word followed by the alternatives ribbon. On the test split at 1.0x:

- W gives the same top-1, top-3, top-4 and MRR as B on all 2000 items: pooled 78.0 / 88.6 / 90.1, natural 94.0 / 98.3.
- B itself matches the step-2 record (`scripts/glide_bench/beam/B-beam-noise1.0.per_item.jsonl.gz`) on all 2000 items.
- The engine never fell back to the legacy decoder (0 of 2240 decodes, warm-up included).
- Only the recall column differs, because the engine keeps just the four words it shows.
- Latency through the engine: p50 1.03 ms, p95 2.28 ms.

The smoke test asserts the same thing on its 40 items: W's ranks equal B's, item by item, with no fallback.

### Other geometries (glide-fix)

The weights were tuned on one board only: portrait, default prefs, Key Height (`key_h`) 1.2, with a row pitch of 160 / 151 = 1.060 key widths. The decoder works in key widths, so a different row pitch mis-scales its y sigma and its segment and chord costs.

- `key_h` (0.8-1.5) scales the row heights and not the key width: the row pitch is 0.768 kw at 0.8 and 1.278 kw at 1.5.
- The landscape console board has a pitch of 0.943 kw.

**Fix.** The decoder now takes the board's row pitch: the median gap between letter rows, `GlideStroke.rowPitch()`, passed in by `GlideDecodeRouter`. It scales y by `(1.060 / (rowPitch/keyWidth))^aspectGamma` (`aspectGamma` = 1, clamped to 0.5..2), so the rows land where the tuned board has them. On the tuned board the scale is exactly 1, and the portrait run is item-for-item identical to `beam/B-beam-noise1.0` (2000 of 2000 records equal).

**Bench.** `GLIDE_BENCH_BOARD=portrait-kh0.8 | portrait-kh1.5 | landscape`. The items are always the default portrait board's, so every board decodes the same words, contexts and seeds; only the strokes differ, played through the real view with that geometry. Results are on the test split at 1.0x, top-1 / top-3 %. W (the wired engine path) equals B item for item on every board, with 0 legacy fallbacks.

| board | row pitch | pooled | natural | stratified | ambiguous | double-letter | len 2 | len 3 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| portrait, key_h 1.2 (tuned) | 1.060 kw | 78.0 / 88.6 | 94.0 / 98.3 | 71.2 / 83.4 | 70.0 / 91.0 | 72.2 / 85.5 | 48.3 / 64.6 | 52.5 / 69.6 |
| portrait, key_h 0.8, no correction | 0.768 kw | 76.0 / 88.4 | 94.3 / 99.3 | 68.3 / 82.3 | 67.0 / 92.0 | 69.8 / 82.7 | 47.5 / 65.4 | 52.5 / 68.3 |
| portrait, key_h 0.8, **corrected** | | **78.1 / 89.1** | 94.2 / 98.8 | **71.3 / 83.8** | **71.0 / 92.0** | 71.8 / 85.9 | 48.3 / 66.3 | 54.2 / 69.6 |
| portrait, key_h 1.5, no correction | 1.278 kw | 78.0 / 88.1 | 94.0 / 97.7 | 71.3 / 82.9 | 70.0 / 90.0 | 71.4 / 86.3 | 48.3 / 64.6 | 54.6 / 67.9 |
| portrait, key_h 1.5, **corrected** | | 78.1 / 88.4 | 94.7 / 98.5 | 70.9 / 83.1 | 71.0 / 90.5 | 70.2 / 85.1 | 48.8 / 64.6 | 53.8 / 69.2 |
| landscape, before the gap-down fix | 0.943 kw | 62.6 / 74.1 | 79.8 / 86.0 | 55.2 / 68.3 | 55.0 / 72.5 | 54.1 / 66.3 | 41.3 / 57.5 | 42.1 / 57.9 |
| landscape, **gap-down arming + corrected** | | **69.9 / 82.8** | **87.8 / 94.3** | **62.0 / 76.8** | **63.0 / 84.0** | 60.8 / 74.9 | 44.6 / 62.9 | 46.7 / 64.2 |

Paired differences (`compare.py`, word-bootstrapped 95% CI), pooled top-1:

- Correction at key_h 0.8: **+2.1 (+1.2..+3.0)**. Stratified +2.9 (+1.8..+4.1), ambiguous +4.0 (+0.5..+7.5).
- Correction at key_h 1.5: +0.1 (-0.5..+0.8), neutral on top-1. Top-4 is +0.7 (+0.1..+1.2).
- Landscape: the correction alone was neutral (62.8 without it, 62.6 with it).

The trace model draws y noise in key HEIGHTS (`sigmaY` in kh), so it assumes a finger's vertical spread scales with the row. The correction encodes that assumption too, which flatters it on this bench. Real touch spread is partly absolute (FFitts: sigma^2 = a + b W^2). `aspectGamma` = 0.5 is the hedge between the two models; it scored 77.8 at key_h 0.8 and 77.9 at key_h 1.5, close to gamma 1. Real traces at a non-default key_h should settle it.

**Landscape capture fix.** Before this fix, landscape captured only 88.3% of the strokes (portrait 98.6%). Unlike portrait, landscape had no gap-down arming, so a stroke whose touch-down landed in a key gap fired nothing. `NativeLandscapeKeyboardView.armGlideFromGapDown` is the portrait twin, with the same gates. It brings capture to 98.7% and pooled top-1 up by **+7.3 (+6.1..+8.5)**, natural by +8.0.

Landscape is still about 8 points below portrait. This holds within one half as well as across the console: 2-letter words are 44.6 vs 48.3. The weights were never tuned on this board, and raising `maxFrames` for the long console-crossing strokes made it worse (80 -> 200: 67.9). It is the next thing to tune, on a landscape DEV split.

Per-item files are in `scripts/glide_bench/geometry/`.

### Double-letter cue ablation

The DWELL cue (held >= 60 ms) and the LOOP cue (returns within 0.2 kw) mirror what the synth injects for a doubled letter. `dblCue=0` turns both off. Double-letter words: 72.2 -> 71.4 top-1, 85.5 -> 85.1 top-3. Pooled: -0.1 (-0.3..+0.0). The decoder's double-letter accuracy therefore barely depends on those synth-specific behaviours, and the cues are worth about a point. File: `geometry/B-port-nocue-noise1.0.per_item.jsonl.gz`.

### How to run B and the tuner

```
GLIDE_BENCH=1 GLIDE_BENCH_DECODERS=A,B <runner> xyz.mdhv.clackpad.GlideBenchTest   # B0 = B without context, W = the wired engine path
#   GLIDE_BENCH_SPLIT=test|dev      (default test; tune on dev only)
#   GLIDE_BENCH_BOARD=portrait|portrait-kh0.8|portrait-kh1.5|landscape   (default portrait)
#   GLIDE_BEAM_PARAMS="wLm=1.1,sx=0.4"   override any GlideBeamDecoder.Params field
GLIDE_TUNE=1 GLIDE_TUNE_SPEC="wLm:0.9|1.1;sx:0.32|0.4" <runner> xyz.mdhv.clackpad.GlideBenchTest
#   GLIDE_TUNE_SCALE (0.5), GLIDE_TUNE_NOISE (1.0), GLIDE_TUNE_ROUNDS (1),
#   GLIDE_TUNE_CONFIGS="a=1,b=2;..." (whole configurations), GLIDE_TUNE_SHOW / GLIDE_TUNE_FILTER (failure dump)
```
