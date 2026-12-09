# Glide typing benchmark

This benchmark measures how accurately the keyboard turns a glide (swipe) stroke into the intended word. The traces are synthetic but realistic, they are played through the real portrait board, and they are decoded against the real dictionary. Everything is seeded, so a run is reproducible to the item, and two decoders can be compared on identical strokes.

- Code:
  - `clackpad/app/src/test/kotlin/xyz/mdhv/clackpad/GlideTraceSynth.kt` (trace model)
  - `GlideBench.kt` (sampler, capture driver, decoder interface, metrics)
  - `GlideBenchTest.kt` (the runs)
- Baseline per-item results: `scripts/glide_bench/baseline/`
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
