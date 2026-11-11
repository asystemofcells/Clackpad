package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns

/**
 * The Android half of opening a file in Jotpad: resolve a Uri's name and type, read it through [NoteImport]'s
 * guards, and turn it into a note that keeps the file's NAME as its title and the Uri as a `source:` pointer
 * (the pointer is what "Save back" writes to). No network: only [android.content.ContentResolver] reads of a Uri
 * the user handed over.
 */
object NoteImporter {
    sealed class Outcome {
        /** [existing] is true when this exact source was already imported: that note is opened, never overwritten. */
        data class Imported(val note: Note, val existing: Boolean) : Outcome()
        data class Refused(val reason: String) : Outcome()
    }

    fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /**
     * Import [uri]. [persist] asks for a persistable read+write grant (only meaningful for an
     * ACTION_OPEN_DOCUMENT result; an ACTION_VIEW/SEND grant is one-shot and the take quietly fails, which only
     * means "Save back" will later say it cannot write and offer Export).
     */
    fun importUri(context: Context, uri: Uri, persist: Boolean, store: NoteStore = NoteStore.forContext(context)): Outcome {
        if (persist) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onFailure {
                // Read-only provider: keep what we can.
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
        if (IntentGuards.isOwnPrivateFile(context.dataDir, uri.scheme, uri.path))
            return Outcome.Refused("That file is not one Clackpad can open.")
        val key = uri.toString()
        store.list().firstOrNull { it.source == key }?.let { return Outcome.Imported(it, existing = true) }

        val name = displayName(context, uri)
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (!NoteImport.isTextLike(name, mime)) return Outcome.Refused("That does not look like a text or Markdown file.")
        val result = try {
            context.contentResolver.openInputStream(uri)?.use { NoteImport.read(it) }
                ?: return Outcome.Refused("Could not open that file.")
        } catch (e: Exception) {
            return Outcome.Refused("Could not read that file.")
        }
        return when (result) {
            is NoteImport.Result.Refused -> Outcome.Refused(result.reason)
            is NoteImport.Result.Ok -> {
                val note = try {
                    store.create(result.text, mapOf(
                        NoteFormat.KEY_TITLE to NoteImport.titleFor(name),
                        NoteFormat.KEY_SOURCE to key,
                    ))
                } catch (e: java.io.IOException) { return Outcome.Refused("There is not enough free space to save that.") }
                    ?: return Outcome.Refused("That file is too large for a note.")
                Outcome.Imported(note, existing = false)
            }
        }
    }

    /** Shared text (a WhatsApp / browser "Share" to Clackpad) becomes a note. */
    fun importText(context: Context, text: String, store: NoteStore = NoteStore.forContext(context)): Outcome {
        val clean = JotCapture.normalize(text)
        if (clean.isEmpty()) return Outcome.Refused("Nothing to save.")
        val note = try { store.create(clean) } catch (e: java.io.IOException) { return Outcome.Refused("There is not enough free space to save that.") }
            ?: return Outcome.Refused("That text is too large for a note.")
        return Outcome.Imported(note, existing = false)
    }

    /** Write [text] back to [uri] (truncating). Returns an error message, or null on success. */
    fun writeBack(context: Context, uri: Uri, text: String): String? = try {
        val out = context.contentResolver.openOutputStream(uri, "wt")
        if (out == null) "Could not open the original file for writing."
        else { out.use { it.write(text.toByteArray(Charsets.UTF_8)); it.flush() }; null }
    } catch (e: Exception) {
        "Could not write to the original file."
    }
}
