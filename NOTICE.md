# Third-party notices

Clackpad's own source is unaffected by anything below — this file exists
because the `:llama-native` module (added for local `.gguf` model inference,
see `docs/ARCHITECTURE_NOTES.md`'s "Local GGUF inference" section) compiles
real upstream C/C++ source at build time rather than a Kotlin/Java
dependency, so it doesn't show up in any Gradle-generated open-source
licenses screen the way Maven dependencies do. It is listed here by hand
instead.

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
