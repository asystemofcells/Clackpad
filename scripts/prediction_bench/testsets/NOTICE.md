# Notice: benchmark test data

These files are small held-out excerpts used ONLY to evaluate the keyboard's prediction and autocorrect (see docs/PREDICTION_BENCHMARK.md). They are not part of the app and ship in no APK. Each `<source>.*.jsonl` file is text from the dataset named below, redistributed under that dataset's licence with the attribution given. Only datasets whose licence permits redistribution with attribution are included; non-commercial, share-alike and unclear-licence sources (DailyDialog, EmpatheticDialogues, Wikipedia misspelling list, Birkbeck corpus) and web-crawl text (C4) are NOT copied here and are regenerated from their original hosts by `scripts/prediction_bench/fetch_corpora.py` + `make_splits.py`.

- **sms_uci** (CC BY 4.0): Almeida, T.A. and Hidalgo, J.M.G. (2011). SMS Spam Collection. UCI Machine Learning Repository. doi:10.24432/C5CC84. CC BY 4.0.
- **oasst1** (Apache-2.0): OpenAssistant Conversations Dataset (OASST1), LAION/OpenAssistant contributors, Apache-2.0. https://huggingface.co/datasets/OpenAssistant/oasst1
- **hh_rlhf_helpful** (MIT): Bai et al. (2022), Anthropic HH-RLHF dataset, MIT licence. https://huggingface.co/datasets/Anthropic/hh-rlhf (only the crowd-worker 'Human:' turns are used).
- **tatoeba_eng** (CC BY 2.0 FR (a CC0 subset exists; this file is the full per-language export)): Tatoeba contributors, https://tatoeba.org, CC BY 2.0 FR.
- **gutenberg** (Public domain (US)): Project Gutenberg ebooks (public domain in the USA); Gutenberg boilerplate stripped.

`curated_*.jsonl` (except the misspelling file) and `lists/phrases_curated.txt`: written by hand for this repository (same licence as the repo).

`curated_misspell_curated.jsonl` (typed -> gold word pairs): picked by hand from commonly cited misspellings, but most of the pairs also occur in public lists: 143 of 190 are verbatim entries of Wikipedia's "Lists of common misspellings/For machines" (Wikipedia contributors, https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings/For_machines, CC BY-SA 4.0), 149 are in the Birkbeck spelling-error corpus (R. Mitton; licence not stated) and 34 in the aspell test list. The pairs are facts, not prose, but this file is attributed to Wikipedia and distributed under CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/); it is used for evaluation only and feeds no shipped data. The full Wikipedia, Birkbeck and aspell lists are NOT copied here.

`lists/top_*.tsv`, `lists/phrases_top.*`: aggregate frequency counts computed from the train splits of the sources above.
