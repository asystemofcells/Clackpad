package xyz.mdhv.clackpad

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/**
 * The real side effects behind [ExtActionEnv]. [commit] types text into the focused field (the Tools Panel passes
 * `host::commitText`; the Settings and page hosts pass null, so insertText is refused there: there is no field).
 */
class AndroidExtensionActionEnv(private val context: Context, private val commit: ((String) -> Unit)?) : ExtActionEnv {

    override fun clipboardText(): String? = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()

    override fun insertText(text: String): Boolean = commit?.let { it(text); true } ?: false

    override fun openUri(uri: String): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (e: ActivityNotFoundException) { false } catch (e: SecurityException) { false }

    override fun share(text: String, subject: String): Boolean = try {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        if (subject.isNotEmpty()) send.putExtra(Intent.EXTRA_SUBJECT, subject)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) { false }

    override fun copy(text: String): Boolean = runCatching {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("", text)); true
    }.getOrDefault(false)

    override fun launchPage(extId: String, page: String): Boolean = try {
        context.startActivity(ExtensionPageActivity.intent(context, extId, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) { false }

    override fun openSettings(extId: String): Boolean = try {
        context.startActivity(ExtensionsActivity.intent(context, extId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) { false }

    override fun saveToFolder(folderUri: String, fileName: String, content: String, append: Boolean): Boolean =
        ExtensionFolderWriter.write(context, folderUri, fileName, content, append)
}

/**
 * Writes a text file into a folder the user granted once through ACTION_OPEN_DOCUMENT_TREE (the persisted grant is the
 * ONLY access: there is no storage permission). Append reads the existing file (capped), then rewrites it whole, because
 * not every provider supports "wa". A `create` write never overwrites: an existing name becomes "name (2).md".
 */
object ExtensionFolderWriter {
    private const val MAX_EXISTING = 5 * 1024 * 1024

    fun write(context: Context, folderUri: String, fileName: String, content: String, append: Boolean): Boolean = runCatching {
        val cr = context.contentResolver
        val tree = Uri.parse(folderUri)
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val existing = HashMap<String, Uri>()
        cr.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) existing[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        val hit = existing[fileName]
        if (append && hit != null) {
            val old = cr.openInputStream(hit)?.use { ins ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (out.size() <= MAX_EXISTING) { val r = ins.read(buf); if (r < 0) break; out.write(buf, 0, r) }
                out.toByteArray()
            } ?: ByteArray(0)
            if (old.size > MAX_EXISTING) return@runCatching false
            cr.openOutputStream(hit, "wt")?.use { it.write(appended(old, content)) } ?: return@runCatching false
            return@runCatching true
        }
        val target = if (hit == null) fileName else uniqueName(fileName, existing.keys)
        val mime = if (target.endsWith(".txt")) "text/plain" else "application/octet-stream"
        val created = DocumentsContract.createDocument(cr, dir, mime, target) ?: return@runCatching false
        cr.openOutputStream(created, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) } ?: return@runCatching false
        true
    }.getOrDefault(false)

    /** The bytes of a file after an append: a blank line separates the new text from what was there ("\n" if it already ends a line). */
    fun appended(old: ByteArray, content: String): ByteArray {
        val sep = if (old.isNotEmpty() && old.last() != '\n'.code.toByte()) "\n\n" else if (old.isNotEmpty()) "\n" else ""
        return old + (sep + content).toByteArray(Charsets.UTF_8)
    }

    fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        for (i in 2..999) { val n = name.substring(0, dot) + " ($i)" + name.substring(dot); if (n !in taken) return n }
        return name.substring(0, dot) + " (${System.currentTimeMillis()})" + name.substring(dot)
    }
}
