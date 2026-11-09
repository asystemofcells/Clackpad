package xyz.mdhv.clackpad

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Opening .txt / .md files in Jotpad: what is accepted, how the bytes become text, and what is refused.
 * Pure Kotlin — [NotesActivity] and [NoteEditorActivity] only do the Uri plumbing.
 *
 *  - SIZE: more than [MAX_BYTES] (2 MiB) is refused with a message, and [read] never loads more than
 *    `MAX_BYTES + 1` bytes of a larger file, so a huge or endless stream cannot exhaust memory.
 *  - ENCODING: UTF-8, with or without a BOM (the BOM is dropped); UTF-16 with a BOM is decoded too (Windows
 *    Notepad's "Unicode" files). Anything else that is not valid UTF-8 is refused rather than shown as mojibake.
 *  - BINARY: a NUL byte in the first 8 KiB means "not a text file"; never decoded, never crashes.
 *  - LINE ENDINGS are normalised to LF (so "Save back" writes LF).
 *  - TYPE: a document counts as text when its MIME type is any text type or Markdown's, or when it arrives as
 *    `application/octet-stream` (which is how .md often arrives) with a text-like extension.
 */
object NoteImport {
    const val MAX_BYTES = NoteStore.MAX_BYTES
    private const val SNIFF = 8192

    private val TEXT_EXTENSIONS = setOf("txt", "md", "markdown", "mdown", "mkd", "text", "log")

    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Refused(val reason: String) : Result()
    }

    /** MIME types for ACTION_OPEN_DOCUMENT: text of any kind, plus octet-stream for the .md that arrives as one. */
    val PICKER_MIME_TYPES: Array<String> = arrayOf("text/*", "application/octet-stream", "application/x-markdown")

    fun extension(name: String?): String =
        name?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT).orEmpty()

    /** Whether a document with this display [name] and MIME [mime] is something to import as text. */
    fun isTextLike(name: String?, mime: String?): Boolean {
        val m = mime?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (m.startsWith("text/") || m == "application/x-markdown" || m == "text/markdown") return true
        if (m.isEmpty() || m == "application/octet-stream") return extension(name) in TEXT_EXTENSIONS
        return false
    }

    /** Read at most [MAX_BYTES] (+1 to detect overflow) from [stream] and decode it. The stream is not closed. */
    fun read(stream: InputStream): Result {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_BYTES) return Result.Refused("That file is larger than 2 MB, which is more than a note can hold.")
            out.write(buf, 0, n)
        }
        return decode(out.toByteArray())
    }

    fun decode(bytes: ByteArray): Result {
        if (bytes.size > MAX_BYTES) return Result.Refused("That file is larger than 2 MB, which is more than a note can hold.")
        if (bytes.isEmpty()) return Result.Ok("")
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
            else -> {
                val head = minOf(bytes.size, SNIFF)
                for (i in 0 until head) if (bytes[i] == 0.toByte()) return Result.Refused("That does not look like a text file.")
                val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
                try {
                    StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
                } catch (e: CharacterCodingException) {
                    return Result.Refused("That file is not UTF-8 text.")
                }
            }
        }
        return Result.Ok(text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n'))
    }

    /** The note title an imported file keeps: its file name, falling back to "Imported file". */
    fun titleFor(displayName: String?): String =
        displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "Imported file"

    /** A file name to offer when exporting [note] (`.md`). */
    fun exportName(note: Note): String {
        val t = note.title
        val base = if (extension(t) in TEXT_EXTENSIONS) t.substringBeforeLast('.') else t
        return NoteFormat.slug(base) + ".md"
    }
}
