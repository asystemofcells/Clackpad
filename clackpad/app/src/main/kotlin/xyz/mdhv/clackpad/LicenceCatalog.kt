package xyz.mdhv.clackpad

import android.content.Context

/**
 * Every third-party component whose notice Clackpad must carry, as one compact list.
 *
 * The in-app Licences screen shows one row per entry (name, short [tag], one-line [whatFor]) and
 * opens the full required text on a tap; nothing is dropped, it is one tap further away. The
 * legal source of truth is NOTICE.md: every [id] has a section or a row in its component index,
 * and every [copyright] marker must appear in both the full text asset and NOTICE.md
 * (LicenceCatalogTest enforces both, so the two cannot drift).
 *
 * Full texts live as assets: [textAsset] names the file. Three of them were already shipped next
 * to the data they cover (the WordNet licence under defs/, Inter's OFL beside the font, G6's
 * MIT beside g6.min.js); the rest are under assets/licences/.
 */
enum class LicenceGroup(val title: String) {
    DICTIONARY("Dictionary data"),
    FONTS("Fonts"),
    GRAPH("Graph"),
    AI("AI models"),
    ART("Stickers & art"),
    CODE("Code"),
}

data class LicenceComponent(
    /** Stable key; also what NOTICE.md's component index lists, in backticks. */
    val id: String,
    val group: LicenceGroup,
    val name: String,
    /** Short licence tag for the chip: "MIT", "OFL-1.1", "CC BY-SA 4.0", ... */
    val tag: String,
    /** One line: what Clackpad uses it for. */
    val whatFor: String,
    /** The project's own page, opened by the sheet's "Open page" button; null if there is none. */
    val url: String?,
    val textAsset: String,
    /** A line of the notice that must appear verbatim in the full text AND in NOTICE.md. */
    val copyright: String,
)

object LicenceCatalog {

    val all: List<LicenceComponent> = listOf(
        // ── Dictionary data ─────────────────────────────────────────────
        LicenceComponent("wordnet", LicenceGroup.DICTIONARY, "WordNet 3.0", "WordNet",
            "Word meanings, synonyms, antonyms", "https://wordnet.princeton.edu",
            "defs/WORDNET-LICENSE.txt", "WordNet 3.0 Copyright 2006 by Princeton University"),
        LicenceComponent("wordfreq", LicenceGroup.DICTIONARY, "wordfreq and english-words", "Apache-2.0",
            "Word frequency list for suggestions", "https://github.com/rspeer/wordfreq",
            "licences/wordfreq.txt", "Apache License 2.0"),
        LicenceComponent("ngram-corpora", LicenceGroup.DICTIONARY, "Next-word corpora", "Mixed open",
            "Word-pair statistics (counts only, no text)", "https://doi.org/10.24432/C5CC84",
            "licences/ngram-corpora.txt", "doi:10.24432/C5CC84"),
        LicenceComponent("jmdict", LicenceGroup.DICTIONARY, "JMdict and KANJIDIC2", "CC BY-SA 4.0",
            "Japanese dictionary", "https://www.edrdg.org/edrdg/licence.html",
            "licences/jmdict.txt", "James William BREEN"),
        LicenceComponent("cc-cedict", LicenceGroup.DICTIONARY, "CC-CEDICT", "CC BY-SA 4.0",
            "Chinese dictionary", "https://www.mdbg.net/chinese/dictionary?page=cc-cedict",
            "licences/cc-cedict.txt", "mdbg.net/chinese/dictionary?page=cc-cedict"),
        LicenceComponent("kanjivg", LicenceGroup.DICTIONARY, "KanjiVG", "CC BY-SA 3.0",
            "Stroke-order graphics", "https://kanjivg.tagaini.net",
            "licences/kanjivg.txt", "Copyright Ulrich Apel"),
        LicenceComponent("wiktextract", LicenceGroup.DICTIONARY, "Wiktionary via Wiktextract", "CC BY-SA 4.0",
            "German, French, Italian, Spanish, Korean, Arabic", "https://kaikki.org",
            "licences/wiktextract.txt", "Tatu Ylonen"),
        // ── Fonts ───────────────────────────────────────────────────────
        LicenceComponent("noto-sans", LicenceGroup.FONTS, "Noto Sans", "OFL-1.1",
            "Letters on the language tiles", "https://openfontlicense.org",
            "licences/noto-sans.txt", "Copyright 2022 The Noto Project Authors"),
        LicenceComponent("inter", LicenceGroup.FONTS, "Inter", "OFL-1.1",
            "Labels on the AI tab's tone cards", "https://github.com/rsms/inter",
            "fonts/Inter-OFL.txt", "Copyright 2016 The Inter Project Authors"),
        LicenceComponent("keypad-fonts", LicenceGroup.FONTS, "Numpad typefaces", "OFL-1.1",
            "Digits on the payment keypad", "https://openfontlicense.org",
            "licences/keypad-fonts.txt", "Copyright 2020 The Arimo Project Authors"),
        // ── Graph ───────────────────────────────────────────────────────
        LicenceComponent("antv-g6", LicenceGroup.GRAPH, "AntV G6", "MIT",
            "Draws the Notes graph and the word graph", "https://g6.antv.antgroup.com",
            "vendor/g6-LICENSE.txt", "Copyright (c) 2018 Alipay.inc"),
        LicenceComponent("asoc-viz", LicenceGroup.GRAPH, "ASOC viz-kit", "Apache-2.0",
            "Draws the charts on Analytics & Trends", "https://github.com/mbaliga/Shared-Libraries-asoc",
            "licences/asoc-viz.txt", "Apache License, Version 2.0"),
        // ── AI models ───────────────────────────────────────────────────
        LicenceComponent("mlkit", LicenceGroup.AI, "Google ML Kit and MediaPipe", "Google / Apache",
            "On-device smart reply, translation, handwriting, rewriting", "https://developers.google.com/ml-kit/terms",
            "licences/mlkit.txt", "developers.google.com/ml-kit/terms"),
        LicenceComponent("models", LicenceGroup.AI, "Downloadable models", "Per model",
            "Optional on-device models you choose to download", "https://ai.google.dev/gemma/terms",
            "licences/models.txt", "Gemma Terms of Use"),
        // ── Stickers & art ──────────────────────────────────────────────
        LicenceComponent("stickers", LicenceGroup.ART, "Bao and Fauna sticker packs", "Original",
            "The built-in sticker packs", null,
            "licences/stickers.txt", "original artwork supplied by the project owner"),
        LicenceComponent("default-gifs", LicenceGroup.ART, "Starter GIFs", "Third-party",
            "The 16 GIFs seeded on first run", null,
            "licences/default-gifs.txt", "licence to them is granted"),
        LicenceComponent("streamline", LicenceGroup.ART, "Streamline “Sharp” icons", "CC BY 4.0",
            "Interface icons", "https://streamlinehq.com",
            "licences/streamline.txt", "Streamline"),
        LicenceComponent("lucide", LicenceGroup.ART, "Lucide icons", "CC BY 4.0",
            "Interface icons", "https://lucide.dev",
            "licences/lucide.txt", "Lucide"),
        // ── Code ────────────────────────────────────────────────────────
        LicenceComponent("fsrs", LicenceGroup.CODE, "FSRS-6 (py-fsrs)", "MIT",
            "Flashcard scheduling in the Wordbook", "https://github.com/open-spaced-repetition/py-fsrs",
            "licences/fsrs.txt", "Copyright (c) 2022 Open Spaced Repetition"),
        LicenceComponent("llama-cpp", LicenceGroup.CODE, "llama.cpp and ggml", "MIT",
            "Runs downloaded .gguf models on the device", "https://github.com/ggml-org/llama.cpp",
            "licences/llama-cpp.txt", "Copyright (c) 2023-2024 The ggml authors"),
        LicenceComponent("android-libs", LicenceGroup.CODE, "AndroidX, Guava, Shizuku API", "Apache-2.0",
            "Core Android, utility and pointer-control libraries", "https://www.apache.org/licenses/LICENSE-2.0",
            "licences/android-libs.txt", "Apache License, Version 2.0"),
    )

    fun inGroup(g: LicenceGroup): List<LicenceComponent> = all.filter { it.group == g }

    /** The full required text, trimmed; empty string if the asset cannot be read (a test failure, never a crash). */
    fun fullText(context: Context, c: LicenceComponent): String =
        runCatching { context.assets.open(c.textAsset).bufferedReader().use { it.readText().trim() } }.getOrDefault("")
}
