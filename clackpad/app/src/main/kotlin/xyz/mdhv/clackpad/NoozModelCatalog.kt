package xyz.mdhv.clackpad

import android.content.Context
import android.net.Uri
import android.os.StatFs

/**
 * Reads Nooz's real, live model catalogue over the cross-app ContentProvider
 * it exposes at a fixed authority (`xyz.mdhv.riverwip.modelcatalog`,
 * independent of which Nooz build variant is installed). Nooz is a separate,
 * optional sibling app — if it isn't installed, or doesn't expose this
 * provider (an older version), every call here fails closed to
 * [Unavailable] rather than throwing, matching the same
 * "absent support hides the feature, never errors" convention Nooz's own
 * cross-app consumer (`UrbanaProvider`) uses.
 *
 * PRIVACY: read-only queries against public model-catalogue metadata (name,
 * size, URL, download state) that Nooz itself already exposes to any app —
 * no data about this device or its user is sent anywhere.
 */
object NoozModelCatalog {
    private const val AUTHORITY = "xyz.mdhv.riverwip.modelcatalog"
    private val MODELS_URI: Uri = Uri.parse("content://$AUTHORITY/models")

    data class NoozModel(
        val id: String,
        val name: String,
        val sizeBytes: Long,
        val downloadUrl: String,
        val state: String,      // not_downloaded | downloading | ready | failed
        val reason: String,
        val progressPct: Int,
    )

    sealed interface Result {
        data object Unavailable : Result
        data class Available(val models: List<NoozModel>) : Result
    }

    fun query(context: Context): Result {
        return try {
            context.contentResolver.query(MODELS_URI, null, null, null, null)?.use { c ->
                val idI = c.getColumnIndex("id"); val nameI = c.getColumnIndex("name")
                val sizeI = c.getColumnIndex("sizeBytes"); val urlI = c.getColumnIndex("downloadUrl")
                val stateI = c.getColumnIndex("state"); val reasonI = c.getColumnIndex("reason")
                val pctI = c.getColumnIndex("progressPct")
                if (idI < 0 || nameI < 0) return Result.Unavailable
                val out = ArrayList<NoozModel>()
                while (c.moveToNext()) {
                    out.add(NoozModel(
                        id = c.getString(idI), name = c.getString(nameI),
                        sizeBytes = if (sizeI >= 0) c.getLong(sizeI) else 0L,
                        downloadUrl = if (urlI >= 0) c.getString(urlI) ?: "" else "",
                        state = if (stateI >= 0) c.getString(stateI) ?: "not_downloaded" else "not_downloaded",
                        reason = if (reasonI >= 0) c.getString(reasonI) ?: "" else "",
                        progressPct = if (pctI >= 0) c.getInt(pctI) else 0,
                    ))
                }
                Result.Available(out)
            } ?: Result.Unavailable
        } catch (e: Exception) {
            Result.Unavailable
        }
    }

    fun startDownload(context: Context, modelId: String) = call(context, "startDownload", modelId)
    fun cancelDownload(context: Context, modelId: String) = call(context, "cancelDownload", modelId)
    fun deleteModel(context: Context, modelId: String) = call(context, "deleteModel", modelId)

    private fun call(context: Context, method: String, modelId: String) {
        runCatching {
            context.contentResolver.call(MODELS_URI, method, modelId, null)
        }
    }

    /** Bytes free where a downloaded model would land on THIS device (Nooz's
     *  own storage-budget check is internal to its process — this is the
     *  equivalent check computed locally, since a byte count is all that
     *  needs to cross the app boundary, not Nooz's implementation of it). */
    fun availableStorageBytes(context: Context): Long =
        runCatching { StatFs(context.filesDir.path).let { it.availableBlocksLong * it.blockSizeLong } }.getOrDefault(0L)

    fun humanReadableSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024 && unitIndex < units.lastIndex) { value /= 1024; unitIndex++ }
        return "%.1f %s".format(value, units[unitIndex.coerceAtLeast(0)])
    }

    /** Same 500MB safety-margin convention as Nooz's own StorageBudget.canDownload. */
    fun fitsOnDevice(context: Context, sizeBytes: Long, safetyMarginBytes: Long = 500L * 1024 * 1024): Boolean =
        availableStorageBytes(context) - sizeBytes >= safetyMarginBytes
}
