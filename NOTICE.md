# Notices and attributions

Clackpad bundles third-party data and assets. Their notices are reproduced here
in full, and the same notices are shown in the app under **Clackpad Config →
About → Licenses & Attribution**.

The `:llama-native` module (added for local `.gguf` model inference, see
`docs/ARCHITECTURE_NOTES.md`'s "Local GGUF inference" section) compiles real
upstream C/C++ source at build time rather than a Kotlin/Java dependency, so
it doesn't show up in any Gradle-generated open-source licenses screen the
way Maven dependencies do. It is listed here by hand instead.

---

## Princeton WordNet 3.0

Word meanings, synonyms and antonyms (`clackpad/app/src/main/assets/defs/`) are a
reformatted subset of Princeton WordNet 3.0 — glosses and synsets extracted into
a compact per-letter format. Reformatting does not discharge the licence's
notice obligation, it inherits it, so the notice below is reproduced verbatim and
in full, as the licence requires of "ALL copies … including modifications".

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
