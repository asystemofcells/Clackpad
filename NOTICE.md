# Notices and attributions

Clackpad bundles third-party data and assets. Their notices are reproduced here
in full, and the same notices are shown in the app under **Clackpad Config →
About → Licenses & Attribution**.

The one exception is the 16 starter GIFs under
`clackpad/app/src/main/assets/default_gifs/`: they are third-party copyrighted
clips and memes supplied by the project owner, with no licence notice to
reproduce, and **no licence to them is granted by this repository**.
`docs/DEFAULT_GIFS.md` lists them, what each apparently is (unverified), and the
licensing caveat the owner must resolve before a public release.

The `:llama-native` module (added for local `.gguf` model inference, see
`docs/ARCHITECTURE_NOTES.md`'s "Local GGUF inference" section) compiles real
upstream C/C++ source at build time rather than a Kotlin/Java dependency, so
it doesn't show up in any Gradle-generated open-source licenses screen the
way Maven dependencies do. It is listed here by hand instead.

---

## Princeton WordNet 3.0

Word meanings, example sentences, synonyms and antonyms (`clackpad/app/src/main/assets/defs/`)
are a reformatted subset of Princeton WordNet 3.0 — the common senses, their examples,
synonyms, antonyms and related words extracted from the full database into a compact per-letter
format by `scripts/build_wordnet_defs.py` (see `docs/DICTIONARY_DATA.md`). Reformatting does not
discharge the licence's notice obligation, it inherits it, so the notice below is reproduced
verbatim and in full, as the licence requires of "ALL copies … including modifications". The same
text also ships inside the app, next to the data, as
`clackpad/app/src/main/assets/defs/WORDNET-LICENSE.txt` (a verbatim copy of the `LICENSE` file of
the WordNet 3.0 distribution), and every definition screen's footer reads "WordNet 3.0 · Princeton
University".

Note the no-publicity clause: this notice is required, and it is *not* permission
to use Princeton's name in store listings or marketing copy.

```
WordNet Release 3.0

This software and database is being provided to you, the LICENSEE, by
Princeton University under the following license.  By obtaining, using
and/or copying this software and database, you agree that you have
read, understood, and will comply with these terms and conditions.:

Permission to use, copy, modify and distribute this software and
database and its documentation for any purpose and without fee or
royalty is hereby granted, provided that you agree to comply with
the following copyright notice and statements, including the disclaimer,
and that the same appear on ALL copies of the software, database and
documentation, including modifications that you make for internal
use or for distribution.

WordNet 3.0 Copyright 2006 by Princeton University.  All rights reserved.

THIS SOFTWARE AND DATABASE IS PROVIDED "AS IS" AND PRINCETON
UNIVERSITY MAKES NO REPRESENTATIONS OR WARRANTIES, EXPRESS OR
IMPLIED.  BY WAY OF EXAMPLE, BUT NOT LIMITATION, PRINCETON
UNIVERSITY MAKES NO REPRESENTATIONS OR WARRANTIES OF MERCHANT-
ABILITY OR FITNESS FOR ANY PARTICULAR PURPOSE OR THAT THE USE
OF THE LICENSED SOFTWARE, DATABASE OR DOCUMENTATION WILL NOT
INFRINGE ANY THIRD PARTY PATENTS, COPYRIGHTS, TRADEMARKS OR
OTHER RIGHTS.

The name of Princeton University or Princeton may not be used in
advertising or publicity pertaining to distribution of the software
and/or database.  Title to copyright in this software, database and
any associated documentation shall at all times remain with
Princeton University and LICENSEE agrees to preserve same.
```

---

## Word frequency list

`clackpad/app/src/main/assets/dict_full_en.txt` is derived from
[wordfreq](https://github.com/rspeer/wordfreq) (Apache License 2.0), filtered
against the Webster's Second and GCIDE word lists distributed with the
[english-words](https://pypi.org/project/english-words/) package (public domain).

---

## Next-word statistics (`ngram_en.bin`)

`clackpad/app/src/main/assets/ngram_en.bin` holds counts-derived statistics only (word and word-pair/triple/quad
probabilities, no text) built by `scripts/build_ngrams.py` from the TRAIN split of these permissively licensed
corpora and nothing else (the build refuses any other source; the licence ledger is in
`docs/PREDICTION_BENCHMARK.md`, section 3):

- Almeida, T.A. and Hidalgo, J.M.G. (2011). SMS Spam Collection. UCI Machine Learning Repository.
  doi:10.24432/C5CC84. CC BY 4.0.
- OpenAssistant Conversations Dataset (OASST1), LAION/OpenAssistant contributors, Apache-2.0
  (prompter messages only).
- Bai et al. (2022), Anthropic HH-RLHF, MIT licence (the crowd-workers' "Human:" turns of `helpful-base` only).
- Tatoeba contributors, https://tatoeba.org, CC BY 2.0 FR.
- C4 (Raffel et al., 2020), hosted by AI2 as `allenai/c4`, ODC-By 1.0, derived from Common Crawl; the underlying
  pages carry their own copyright, and only aggregate n-gram statistics were taken from them.
- Project Gutenberg ebooks (public domain in the USA), boilerplate stripped.

---

## AntV G6

The word-relationship graph is rendered with [AntV G6](https://g6.antv.antgroup.com/)
v5.1.1, vendored as a local asset so the app makes no network request to draw it.

That asset — along with `graph.html` and the WordNet-derived `graph/*.tsv` the
graph reads — no longer lives in this repo: it ships from
[`mbaliga/Shared-Libraries-asoc`](https://github.com/mbaliga/Shared-Libraries-asoc)
as the `word-graph` package, pulled in through the `shared-libraries` submodule
and merged into this APK by an asset source-set. The notice stays reproduced here
because this app still **ships** those bytes; see `shared-libraries/word-graph/NOTICE.md`
for the package's own copy. G6 is distributed under the MIT License:

```
MIT License

Copyright (c) 2018 Alipay.inc

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## llama.cpp

`:llama-native/src/main/cpp/CMakeLists.txt` fetches and compiles
[llama.cpp](https://github.com/ggml-org/llama.cpp) at a pinned commit
(`360e1349f0009c5ad99d21e3c4546b707addc68a`) as part of Clackpad's own build.
llama.cpp — including its bundled `ggml` tensor library — is distributed
under the MIT License:

```
MIT License

Copyright (c) 2023-2024 The ggml authors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to
deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or
sell copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
DEALINGS IN THE SOFTWARE.
```

(Full, current license text: <https://github.com/ggml-org/llama.cpp/blob/master/LICENSE>.)

The JNI bridge in `:llama-native/src/main/cpp/clackpad_llama_jni.cpp` and
`src/main/cpp/logging.h` is Clackpad's own code, adapted from llama.cpp's
own maintained Android reference sample
(`examples/llama.android/lib/src/main/cpp/`) via a sibling app in the same
owner's app constellation (Nooz, `core/inference/src/main/cpp/`) — the
adaptation is licensed under Clackpad's own project license, not llama.cpp's;
only llama.cpp/ggml themselves (fetched as source, compiled unmodified) fall
under the MIT terms above.

---

## Downloadable models (not bundled)

Clackpad's model catalogue (`app/src/main/assets/models_catalogue.json`)
lists third-party AI models the user may optionally download — none are
bundled in the app itself. Each entry carries its own `license` field;
several (the Gemma family, including the one bundled `.task` catalogue
entry) are licensed under Google's
[Gemma Terms of Use](https://ai.google.dev/gemma/terms), a more restrictive
license than MIT/Apache 2.0. See that catalogue file and
`docs/ARCHITECTURE_NOTES.md` for the full per-model provenance and license
notes; Clackpad's Settings UI shows each model's license before the user
downloads it (see `SettingsActivity.confirmAndDownload`).

---

## Icons

- **Streamline "Sharp"** — https://streamlinehq.com — CC BY 4.0
- **Lucide** — https://lucide.dev — CC BY 4.0 (ISC for the icon set)

---

## Noto Sans (language-tile letters)

The big letter on each language tile (A, ß, Ç, È, Ñ, あ, 한, 中, ع, अ, Õ, Ĳ, Ł, Ğ, Ă, Ny, Ng, த, മ in
the Dictionary tab and the Settings language pickers) is drawn from a vector outline, not from text,
so a phone with no CJK, Arabic or Indic font can never show a missing-glyph box. The outlines are
cut from the Bold weight of the six Noto Sans fonts below by `scripts/gen_lang_glyphs.py` and checked
in as path text in `clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/LangGlyphData.kt`. **No font file
is bundled.** The outlines are a Modified Version of the fonts under the SIL Open Font License 1.1,
so the copyright notices and the licence follow, as the licence requires. None of the fonts'
copyright notices declares a Reserved Font Name, and Clackpad does not use the authors' names to
promote itself. Each line below is the copyright notice exactly as the font file carries it (name
table, ID 0), with the font's own family name and version (name IDs 1-5); the licence text is the
OFL 1.1 as shipped in the fonts' own OFL.txt / LICENSE files, which is word for word the same in
all of them:

- **Noto Sans Bold** 2.015 (Latin) — Copyright 2022 The Noto Project Authors (https://github.com/notofonts/latin-greek-cyrillic)
- **Noto Sans Arabic Bold** 2.013 — Copyright 2022 The Noto Project Authors (https://github.com/notofonts/arabic)
- **Noto Sans Devanagari Bold** 2.007 — Copyright 2022 The Noto Project Authors (https://github.com/notofonts/devanagari)
- **Noto Sans Tamil Bold** 2.004 — Copyright 2022 The Noto Project Authors (https://github.com/notofonts/tamil)
- **Noto Sans Malayalam Bold** 2.104 — Copyright 2022 The Noto Project Authors (https://github.com/notofonts/malayalam)
- **Noto Sans JP Bold, Noto Sans KR Bold, Noto Sans SC Bold** 2.004 (the SubsetOTF builds of Noto Sans CJK, https://github.com/notofonts/noto-cjk) — © 2014-2021 Adobe (http://www.adobe.com/).

Noto is a trademark of Google LLC (Google Inc. in the older font files); it is named here only to
say which fonts the outlines come from. The exact files, their SHA-256 and where they were fetched
from are recorded in `scripts/gen_lang_glyphs.py`, and `python3 scripts/gen_lang_glyphs.py --check
<font-dir>` regenerates the file from them and compares it byte for byte.

All six are licensed under the SIL Open Font License, Version 1.1 (https://openfontlicense.org; the fonts' own files give https://scripts.sil.org/OFL, the same licence):

```
-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```

---

## Inter (label font of the AI tab's tone cards)

The labels on the AI tab's tone cards (Rephrase, Shorten, Formal, Casual, Fix grammar) are set in
**Inter Light**, the face of the user's design. A Latin-only subset of the Light weight is bundled as
`clackpad/app/src/main/assets/fonts/Inter-Light-subset.ttf` (42 KB: Basic Latin, Latin-1 and common
punctuation, cut with fontTools from the `@fontsource/inter` 5.3.0 build of Inter 4.001). It is a
Modified Version of the font under the SIL Open Font License 1.1; Inter declares no Reserved Font
Name, and the copyright and licence travel with the file: in its own name table, in
`assets/fonts/Inter-OFL.txt` next to it, here, and in the app under Clackpad Config → About →
Licenses & Attribution. Glyphs outside the subset fall through to the phone's own fonts.

- **Inter** — Copyright 2016 The Inter Project Authors (https://github.com/rsms/inter)

Licensed under the SIL Open Font License, Version 1.1 (https://openfontlicense.org); the full text is
reproduced above, in the Noto Sans section, and is identical.

---

## FSRS (Free Spaced Repetition Scheduler)

Wordbook flashcard scheduling
(`clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/Fsrs.kt`) is a hand port of
**FSRS-6** from the MIT-licensed reference implementation
[`open-spaced-repetition/py-fsrs`](https://github.com/open-spaced-repetition/py-fsrs)
v6.3.2, including its published 21 default parameters. A port is a derivative
work, so MIT's requirement that the notice appear "in all copies or substantial
portions of the Software" applies here exactly as it would to a vendored copy;
the notice is reproduced verbatim and in full below.

Ported from py-fsrs (MIT) only. Deliberately **not** from `ankitects/anki` or
`ankidroid/Anki-Android`, which are AGPL-3.0 / GPL-3.0 — see the provenance
block at the top of `Fsrs.kt`.

```
MIT License

Copyright (c) 2022 Open Spaced Repetition

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## Multilingual dictionaries and stroke order

The German, French, Italian, Spanish, Japanese, Korean, Chinese and Arabic
lookup data, and the Japanese stroke-order paths, live in
`shared-libraries/multilang-dict/assets/mldict/` and are merged into the APK as
assets. They are **bundled**, never fetched: the app performs no network request
for dictionary data, and `scripts/audit_network_calls.sh` enforces that.

All of it is regenerated by `scripts/build_multilang_dict.sh`, which records the
source URL, retrieval date, byte count and SHA256 of every upstream artifact in
`mldict/manifest.json`. That script is the "procedure for regular updating"
EDRDG's licence requires (see below) — it is re-runnable with no hand-work.

Every corpus below is **CC BY-SA**. Share-alike attaches to the *data files*, not
to Clackpad: the reprocessed shard files under `mldict/` are derivative works of
the upstream data and remain available under the same licence as their source.

### JMdict / JMdict_e and KANJIDIC2 — Japanese

Source: <https://www.edrdg.org/> · Licence: **CC BY-SA 4.0**

Copyright over these files is held by James William BREEN and The Electronic
Dictionary Research and Development Group (EDRDG), Monash University. The
bundled Japanese corpus is a reformatted subset of JMdict_e — entries carrying a
`<ke_pri>`/`<re_pri>` priority marker, with glosses and readings extracted into
the compact shard format described in `scripts/multilang_dict.mjs`.

The EDRDG licence imposes two obligations beyond plain attribution, and both are
met deliberately rather than incidentally:

1. **Per-screen acknowledgement.** "If a WWW server is providing a dictionary
   function or an on-screen display of words from the files, the acknowledgement
   must be made on each screen display, e.g. in the form of a message at the foot
   of the screen or page." Clackpad shows the source line at the foot of every
   dictionary result — `MultiLangDict.sourceLine` natively and `ML_SOURCES` in
   `keyboard.html` — in addition to the About screen entry.
2. **Regular updating.** "There must be a procedure for regular updating of the
   data from the most recent versions available… at least once a month. Failure
   to keep the versions up-to-date is a violation of the licence to use the
   data." `scripts/build_multilang_dict.sh` is that procedure. Re-run it, review
   the diff, and commit; `manifest.json` records which snapshot shipped.

Licence: <https://www.edrdg.org/edrdg/licence.html>

### CC-CEDICT — Chinese

Source: <https://www.mdbg.net/chinese/dictionary?page=cc-cedict> · Licence:
**CC BY-SA 4.0** (declared in the distributed file's own header).

The bundled Chinese corpus is a reformatted subset of CC-CEDICT: entries whose
simplified headword is four characters or fewer, with pinyin converted from
CC-CEDICT's tone-number notation to tone marks.

### KanjiVG — stroke order

Source: <https://kanjivg.tagaini.net> · <https://github.com/KanjiVG/kanjivg> ·
Copyright Ulrich Apel · Licence: **CC BY-SA 3.0**

The stroke-order data is the ordered SVG path geometry from KanjiVG's per-kanji
files, with the surrounding markup discarded. 6,703 characters ship.

### Wiktionary via Wiktextract (Kaikki) — de, fr, it, es, ko, ar

Source: <https://kaikki.org/> (Tatu Ylonen's Wiktextract, extracted from English
Wiktionary) · Licence: **CC BY-SA 4.0**

Headwords and glosses only; every other field in the upstream extract is
discarded. Gated to the top 200,000 words of each language's frequency list.

---

## Rejected sources — deliberately NOT bundled

Recorded here because "we looked and said no" is worth documenting, so nobody
re-adds these on the assumption they were merely overlooked.

- **makemeahanzi `graphics.txt`** (Chinese stroke order) — **Arphic Public
  Licence**. Verified against the project's own `COPYING`: `graphics.txt` derives
  from the Arphic PL KaitiM GB / PL UKai fonts and is offered only under the APL.
  The APL defines any subset as a derivative ("adding/deleting some characters
  in/from glyph table"), requires such modifications be made "Freely Available as
  a whole to all third parties" under the APL, and forbids imposing "any further
  restrictions on the recipients' exercise of the rights granted herein" — which
  a proprietary app's distribution terms would do. Not bundled. Chinese
  stroke-order coverage is therefore partial: a hanzi renders strokes only where
  it is also a Japanese kanji present in KanjiVG (~42% of CC-CEDICT's
  single-character headwords). The UI says so per character rather than
  presenting the gap as an error.
- **makemeahanzi `dictionary.txt`** — **LGPL-3.0**. Not bundled; CC-CEDICT covers
  the same need under CC BY-SA.
- **FreeDict** (all pairs) — **GPL-2.0-or-later** for `deu-eng` and `ara-eng`,
  verified from the distributed dictionaries' own headers. Copyleft of that class
  is not something to put inside a proprietary APK. Its coverage was also far
  thinner than the archive sizes suggested (`fra-eng` 8,505 headwords, `spa-eng`
  4,502, and no `kor-eng` at all). Kaikki is used for every European language
  instead. **No FreeDict data ships in any form.**
- **LibreOffice Italian thesaurus** (`th_it_IT_v2.dat`) — GPL-3.0.
- **Chinese Wordnet (CwnGraph)** — GPL-3.0. **HIT Cilin / 同义词词林** —
  non-commercial only. **GermaNet** — requires a negotiated paid licence.

Synonym and antonym data is not shipped for any of the bundled languages:
coverage is too uneven across them to source responsibly alongside the
definitions, so the corpora carry definitions, readings and stroke order only.
