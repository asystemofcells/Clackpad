package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import java.io.File

/**
 * The Android half of Export / Import for vaults: where [NoteExport]'s bytes go (a zip the user saves, a folder they
 * pick, or a share sheet) and how a zip or folder of Markdown is read back through [NoteVaultImport]. Only
 * ContentResolver reads/writes of Uris the user picked; no network.
 */
object NoteExportIo {
    private const val DIR = "vnd.android.document/directory"
    private const val MAX_DEPTH = 8

    fun files(context: Context, format: NoteExport.Format, store: NoteStore = NoteStore.forContext(context)): List<NoteExport.ExportFile> =
        NoteExport.export(format, store.list(), CanvasReconcile.apply(store.loadCanvas(), store.list()).first)

    fun zipName(format: NoteExport.Format) = when (format) {
        NoteExport.Format.OBSIDIAN -> "Clackpad-obsidian-vault.zip"
        NoteExport.Format.LOGSEQ -> "Clackpad-logseq-graph.zip"
        NoteExport.Format.MARKDOWN -> "Clackpad-notes.zip"
    }

    fun writeZip(context: Context, uri: Uri, files: List<NoteExport.ExportFile>): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(NoteExport.zip(files)); it.flush() } != null
    }.getOrDefault(false)

    /** Share sheet intent for a zip written to the cache (the `exports/` path the FileProvider already exposes). */
    fun shareIntent(context: Context, format: NoteExport.Format, files: List<NoteExport.ExportFile>, chooserTitle: String): Intent? = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, zipName(format))
        f.writeBytes(NoteExport.zip(files))
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.getOrNull()

    // ── folders (ACTION_OPEN_DOCUMENT_TREE) ──

    /** Write [files] under the picked folder, creating sub-folders; an existing file of the same name is replaced. */
    fun writeTree(context: Context, treeUri: Uri, files: List<NoteExport.ExportFile>): Int {
        val cr = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        val dirs = HashMap<String, Uri>().apply { put("", rootDoc) }
        fun find(parent: Uri, name: String): Uri? {
            val parentId = DocumentsContract.getDocumentId(parent)
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            cr.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                while (c.moveToNext()) if (c.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
            }
            return null
        }
        fun dir(path: String): Uri? {
            dirs[path]?.let { return it }
            val parent = dir(path.substringBeforeLast('/', ""))  ?: return null
            val name = path.substringAfterLast('/')
            val made = find(parent, name) ?: DocumentsContract.createDocument(cr, parent, DIR, name)
            if (made != null) dirs[path] = made
            return made
        }
        var written = 0
        for (f in files) {
            runCatching {
                val parent = dir(f.path.substringBeforeLast('/', "")) ?: return@runCatching
                val name = f.path.substringAfterLast('/')
                find(parent, name)?.let { DocumentsContract.deleteDocument(cr, it) }
                val mime = if (name.endsWith(".md")) "text/markdown" else "application/octet-stream"
                val doc = DocumentsContract.createDocument(cr, parent, mime, name) ?: return@runCatching
                cr.openOutputStream(doc, "wt")?.use { it.write(f.bytes) }
                written++
            }
        }
        return written
    }

    // ── import ──

    sealed class ImportResult {
        data class Done(val summary: NoteVaultImport.Summary) : ImportResult()
        object Nothing : ImportResult()
        data class Failed(val reason: String) : ImportResult()
    }

    fun importZip(context: Context, uri: Uri, store: NoteStore = NoteStore.forContext(context)): ImportResult = try {
        val entries = context.contentResolver.openInputStream(uri)?.use { NoteVaultImport.readZip(it) }
        when {
            entries == null -> ImportResult.Failed("open")
            entries.isEmpty() -> ImportResult.Nothing
            else -> ImportResult.Done(NoteVaultImport.importAll(store, entries))
        }
    } catch (e: Exception) { ImportResult.Failed(e.message ?: "read") }

    fun importTree(context: Context, treeUri: Uri, store: NoteStore = NoteStore.forContext(context)): ImportResult = try {
        val cr = context.contentResolver
        val out = ArrayList<NoteVaultImport.Entry>()
        var total = 0L
        fun walk(parentId: String, prefix: String, depth: Int) {
            if (depth > MAX_DEPTH || out.size >= NoteVaultImport.MAX_FILES) return
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
            val rows = ArrayList<Array<String?>>()
            cr.query(kids, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) rows += arrayOf(c.getString(0), c.getString(1), c.getString(2), c.getLong(3).toString())
            }
            for (r in rows.sortedBy { it[1] }) {
                val name = r[1] ?: continue
                if (name.startsWith(".")) continue
                val path = prefix + name
                if (r[2] == DIR) { walk(r[0]!!, "$path/", depth + 1); continue }
                if (!NoteVaultImport.isNoteFile(path) || out.size >= NoteVaultImport.MAX_FILES) continue
                val size = r[3]?.toLongOrNull() ?: 0L
                if (size > NoteImport.MAX_BYTES) { out += NoteVaultImport.Entry(path, NoteImport.Result.Refused("too large")); continue }
                total += size
                if (total > NoteVaultImport.MAX_TOTAL_BYTES) return
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, r[0]!!)
                val res = cr.openInputStream(uri)?.use { NoteImport.read(it) } ?: continue
                out += NoteVaultImport.Entry(path, res)
            }
        }
        walk(DocumentsContract.getTreeDocumentId(treeUri), "", 0)
        if (out.isEmpty()) ImportResult.Nothing else ImportResult.Done(NoteVaultImport.importAll(store, out))
    } catch (e: Exception) { ImportResult.Failed(e.message ?: "read") }
}
