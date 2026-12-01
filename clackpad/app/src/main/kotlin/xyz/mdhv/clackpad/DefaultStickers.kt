package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * Versioned default-sticker seeding — the bundled "Bao" and "Fauna" die-cut
 * sticker packs (stickers/android-assets/default_stickers/, wired in via the
 * assets.srcDir line in build.gradle.kts) replace the old flat 25-file
 * default_stickers/ pack that v1's seedDefaultStickersIfNeeded() copied.
 *
 * This is a versioned migration, not a fresh one-time seed: an install that
 * already ran v1 gets its 25 old, badly-cropped files removed and every new
 * pack file added; an install that never seeded anything just gets the new
 * pack. v2 -> v3 is a refresh, not a shape change: the pack ARTWORK was
 * corrected in place (stray sticker fragments, the Bao/Fauna scale mismatch,
 * the Fauna die-cut border) with every file name unchanged, so every
 * v2-seeded pack file is deleted and re-copied to pick up the fix — sticker
 * favourites are keyed by file name (see StickerFavorites), so they survive
 * this untouched. A user's own imported/created stickers are never touched —
 * deletes only ever target the known v1 file names or a `"default_bao_"` /
 * `"default_fauna_"` prefix, and copies only ever land under names this pack
 * would produce, skipping any that already exist.
 *
 * [plan] is the pure, Android-free planning half (fully unit-testable);
 * [seedIfNeeded] is the thin Android-facing shell that walks `assets`, does
 * the actual delete/copy I/O, and persists the seeded version.
 */
object DefaultStickers {

    /**
     * Bump this whenever the bundled default-sticker pack changes shape. v4 added the Toolz pack; v5 removed it again
     * (an install seeded at v4 still holds the 28 `default_toolz_*` files, so v5 deletes them; see [REMOVED_PACKS]).
     */
    const val SEED_VERSION = 5

    /**
     * Packs that shipped once and were withdrawn, as the asset folder name under default_stickers/. The shared-libraries
     * submodule still carries their artwork and manifest entries, so [plan] never copies from these folders (the build
     * also leaves them out of the APK, see `ignoreAssetsPattern` in build.gradle.kts) and a pre-[REMOVED_IN] install has
     * their seeded `default_<pack>_` files deleted. A user's own stickers never match that prefix.
     */
    val REMOVED_PACKS: Set<String> = setOf("toolz")

    /** The seed version that withdrew [REMOVED_PACKS]. */
    private const val REMOVED_IN = 5

    /** Int pref: the seed version last completed. 0/absent = never seeded, or only [LEGACY_PREF] is set. */
    const val PREF_VERSION = "default_stickers_seed_version"

    /** v1's "have we ever seeded" boolean flag. Read-only here — kept solely to detect a v1 install. */
    const val LEGACY_PREF = "default_stickers_seeded"

    /**
     * The 25 file names v1's seedDefaultStickersIfNeeded() actually wrote into
     * stickersDir() — "default_" + each old flat asset file's name. Any of
     * these still present in a user's sticker dir are the old, badly-cropped
     * art and are removed as part of the v2 migration; nothing else ever is.
     */
    val LEGACY_NAMES: Set<String> = setOf(
        "annoyed_crossed", "bird_friend", "celebrate_cheer", "content_blush", "crying",
        "daydream", "excited_fistpump", "giggle_shy", "grateful_heart", "greeting_garland",
        "happy_determined", "headache", "hug_self", "loving_heart", "pondering", "reading",
        "sad", "shrug_question", "shy_blush", "sleepy", "spa_mask", "surprised",
        "thinking_hmm", "thumbsup", "wave_hello",
    ).map { "default_$it.png" }.toSet()

    /**
     * The seeded file name for an asset path relative to default_stickers/,
     * e.g. "bao/01-core-emotions/02-laughing-tears.png" ->
     * "default_bao_01-core-emotions_02-laughing-tears.png", and
     * "fauna/03-lanternfly.png" -> "default_fauna_03-lanternfly.png".
     */
    fun destName(assetRelPath: String): String =
        "default_" + assetRelPath.replace("/", "_")

    /** One planned copy: asset path relative to default_stickers/, its seeded name, and its manifest-order index. */
    data class Copy(val assetRelPath: String, val destName: String, val index: Int)

    data class SeedPlan(val deletes: List<String>, val copies: List<Copy>)

    /**
     * Pure planning: given the manifest-ordered list of asset paths under
     * default_stickers/ (as a recursive walk of `context.assets` would
     * produce them — bao's categories in order, then fauna, then flora), the
     * sticker file names that already exist in the destination directory, and
     * the seed version last recorded in prefs, decide what to delete and what
     * to copy.
     *
     * `storedVersion >= SEED_VERSION` is a no-op. Otherwise: deletes start with
     * every [LEGACY_NAMES] entry actually present in [existingNames] — never
     * anything else from that set, so the user's own stickers are never at
     * risk. When [storedVersion] is 1 or 2 (a v1 or v2 install stepping up to
     * v3), the pack artwork itself was corrected in place (stray sticker
     * fragments, the Bao/Fauna scale mismatch, the Fauna die-cut border) —
     * every v2-seeded pack file needs replacing, not just newly-added ones —
     * so every name in [existingNames] that starts with `"default_bao_"` or
     * `"default_fauna_"` is deleted too. That prefix check is deliberately
     * narrower than a bare `"default_"`: it never matches the v1 flat names
     * (already covered by [LEGACY_NAMES] above) and never matches a user's
     * own `"sticker_<nanoTime>.png"` import or another app's file. Copies are
     * every ".png" entry of [assetPaths] (manifest.json and any other
     * non-png entry is skipped) whose [destName] isn't already present after
     * the deletes above are applied; each copy's `index` is its position in
     * [assetPaths], not its position among the copies — an already-present
     * file is skipped without renumbering anything after it, so index always
     * reflects true manifest order.
     */
    fun plan(assetPaths: List<String>, existingNames: Set<String>, storedVersion: Int): SeedPlan {
        if (storedVersion >= SEED_VERSION) return SeedPlan(emptyList(), emptyList())

        val legacyDeletes = LEGACY_NAMES.filter { it in existingNames }
        val refreshDeletes = if (storedVersion in 1..2) {
            existingNames.filter { it.startsWith("default_bao_") || it.startsWith("default_fauna_") }
        } else {
            emptyList()
        }
        val removedPackDeletes = if (storedVersion < REMOVED_IN) {
            existingNames.filter { n -> REMOVED_PACKS.any { n.startsWith("default_${it}_") } }
        } else {
            emptyList()
        }
        val deletes = (legacyDeletes + refreshDeletes + removedPackDeletes).distinct()
        val namesAfterDeletes = existingNames - deletes.toSet()

        val copies = mutableListOf<Copy>()
        assetPaths.forEachIndexed { index, path ->
            if (!path.endsWith(".png")) return@forEachIndexed
            if (REMOVED_PACKS.any { path.startsWith("$it/") }) return@forEachIndexed
            val dest = destName(path)
            if (dest in namesAfterDeletes) return@forEachIndexed
            copies += Copy(path, dest, index)
        }

        return SeedPlan(deletes, copies)
    }

    /**
     * Recursively lists every file under [assetDir] in [context]'s assets,
     * as paths relative to [assetDir], in sorted-per-directory-level order —
     * for default_stickers/ that's bao/00-originals .. 04-everyday-life, then
     * fauna, then flora (alphabetical already gives exactly that order). A
     * name with no "." extension whose own assets.list() is non-empty is
     * treated as a directory; everything else is a leaf file.
     */
    private fun listAssetsRecursively(context: Context, assetDir: String): List<String> {
        val out = mutableListOf<String>()
        fun walk(dir: String) {
            val names = context.assets.list(dir)?.sorted() ?: return
            for (name in names) {
                val childPath = if (dir.isEmpty()) name else "$dir/$name"
                val grandchildren = context.assets.list(childPath)
                val isDir = !name.contains('.') && !grandchildren.isNullOrEmpty()
                if (isDir) {
                    walk(childPath)
                } else {
                    out += childPath.removePrefix("$assetDir/")
                }
            }
        }
        walk(assetDir)
        return out
    }

    /**
     * Runs the v2 migration if needed: deletes any v1 legacy files still
     * present, copies every not-yet-seeded pack file, then records
     * SEED_VERSION. The actual delete/copy work runs on a background thread
     * so the IME's onCreate never blocks on ~114 file copies; only the cheap
     * pref reads and the (already-satisfied, in the common case) plan
     * computation happen synchronously.
     *
     * Safe to call from every onCreate: once storedVersion >= SEED_VERSION
     * this returns immediately having done nothing.
     */
    /**
     * Copies one asset to `<dst>.seeding.tmp` and renames it into place, so [dst] is either absent or whole. A plain
     * `outputStream()` copy killed mid-way (or out of space) left a TRUNCATED file under the final name, which the
     * "skip files that exist" plan then kept forever. A failure removes the scratch file and rethrows.
     */
    internal fun copyAtomically(
        open: () -> java.io.InputStream, dst: File,
        openOutput: (File) -> java.io.OutputStream = { java.io.FileOutputStream(it) },
    ) {
        val tmp = File(dst.parentFile, dst.name + ".seeding.tmp")
        try {
            open().use { input -> openOutput(tmp).use { output -> input.copyTo(output) } }
            if (!tmp.renameTo(dst)) throw java.io.IOException("could not move ${tmp.name} into place")
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    fun seedIfNeeded(context: Context, prefs: SharedPreferences, dir: File) {
        val storedVersion = when {
            prefs.contains(PREF_VERSION) -> prefs.getInt(PREF_VERSION, 0)
            prefs.getBoolean(LEGACY_PREF, false) -> 1
            else -> 0
        }
        if (storedVersion >= SEED_VERSION) return

        val assetPaths = listAssetsRecursively(context, "default_stickers")
        val existingNames = dir.list()?.toSet() ?: emptySet()
        val seedPlan = plan(assetPaths, existingNames, storedVersion)

        if (seedPlan.deletes.isEmpty() && seedPlan.copies.isEmpty()) {
            prefs.edit().putInt(PREF_VERSION, SEED_VERSION).commit()
            return
        }

        Thread {
            val seedTime = System.currentTimeMillis()

            for (name in seedPlan.deletes) {
                runCatching { File(dir, name).delete() }
                    .onFailure { android.util.Log.e("Clackpad", "failed to delete legacy sticker $name", it) }
            }

            var allCopied = true
            for (copy in seedPlan.copies) {
                val ok = runCatching {
                    val dst = File(dir, copy.destName)
                    copyAtomically({ context.assets.open("default_stickers/${copy.assetRelPath}") }, dst)
                    dst.setLastModified(seedTime - copy.index * 1000L)
                }.onFailure {
                    android.util.Log.e("Clackpad", "failed to seed default sticker ${copy.assetRelPath}", it)
                }.isSuccess
                if (!ok) allCopied = false
            }

            // commit(), not apply(): the IME process can be SIGKILLed at any
            // time. A lost write just re-seeds (idempotent — already-copied
            // files are skipped by name next time); a premature one would
            // record "done" before the copies actually landed on disk. For the
            // same reason a copy that FAILED (disk full) leaves the version
            // unrecorded, so the next start tries again instead of never.
            if (allCopied) prefs.edit().putInt(PREF_VERSION, SEED_VERSION).commit()
        }.start()
    }
}
