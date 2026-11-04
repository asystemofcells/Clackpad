package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * Invisible landing point for files and shared text handed to Clackpad from other apps:
 *
 *  - ACTION_VIEW of a `.txt` / `.md` (text/plain, text/markdown, or octet-stream named `*.md`):
 *    imported as a note titled with the file's name, opened in the editor.
 *  - ACTION_SEND with a file (EXTRA_STREAM): same.
 *  - ACTION_SEND with plain text (EXTRA_TEXT) — a WhatsApp / browser / Claude-app "Share" to Clackpad: saved as a
 *    note and opened.
 *
 * Declared in the manifest with those filters. No UI of its own: it imports, starts [NoteEditorActivity] and
 * finishes, or toasts why it could not (too large, binary, not UTF-8).
 */
class NoteOpenActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Exported, and in the same process as the keyboard: whatever a foreign intent makes throw must not escape.
        runCatching { handle(intent) }.onFailure {
            android.util.Log.w("Clackpad", "NoteOpenActivity could not handle the intent", it)
            Toast.makeText(this, "Could not open that.", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    @Suppress("DEPRECATION")
    private fun streamOf(i: Intent): Uri? =
        if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun handle(i: Intent?) {
        i ?: return
        val outcome: NoteImporter.Outcome = when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { NoteImporter.importUri(this, it, persist = false) }
            Intent.ACTION_SEND -> {
                val stream = streamOf(i)
                when {
                    stream != null -> NoteImporter.importUri(this, stream, persist = false)
                    else -> i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { NoteImporter.importText(this, it.toString()) }
                }
            }
            else -> null
        } ?: NoteImporter.Outcome.Refused("Nothing to open.")
        when (outcome) {
            is NoteImporter.Outcome.Imported -> startActivity(NoteEditorActivity.intent(this, outcome.note.id))
            is NoteImporter.Outcome.Refused -> Toast.makeText(this, outcome.reason, Toast.LENGTH_LONG).show()
        }
    }
}
