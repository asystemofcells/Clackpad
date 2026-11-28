package xyz.mdhv.clackpad

import org.json.JSONObject

data class CatalogEntry(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val permissions: List<String>,
    val packageUrl: String,
    val sha256: String,
    val homepage: String?,
    val iconUrl: String?,
    /** official | community | fan-made, as the catalog says; see [CatalogClient.effectiveStatus]. */
    val status: String,
    val noncommercial: Boolean,
    val minClackpad: Int,
    /** Optional listing fields (clackpad-catalog/1 additions); absent in older catalogs. */
    val category: String? = null,
    val tags: List<String> = emptyList(),
    /** Package size in bytes, as the catalog states it (display only; the download is capped separately). */
    val sizeBytes: Int? = null,
)

sealed class CatalogResult {
    class Ok(val entries: List<CatalogEntry>, val skipped: Int) : CatalogResult()
    /** The device has no network: the screen says "Offline". */
    object Offline : CatalogResult()
    /** The source did not answer, or answered something that is not a catalog: "catalog unavailable", said calmly. */
    object Unavailable : CatalogResult()
}

sealed class DownloadResult {
    class Ok(val pkg: ExtensionPackage) : DownloadResult()
    /** The bytes do not match the catalog's sha256: nothing is installed or even unpacked. */
    object HashMismatch : DownloadResult()
    /** The package is not what its catalog entry says (different id/version, or more permissions than listed). */
    object EntryMismatch : DownloadResult()
    class Failed(val kind: TransportResult.Kind) : DownloadResult()
    class Rejected(val issues: List<ExtIssue>) : DownloadResult()
}

/**
 * CLACKPAD EXTENSIONS: the public catalog (`clackpad-catalog/1`, a static `index.json`; docs/EXTENSIONS_CATALOG.md).
 * Pure logic over an [ExtTransport], so it is tested with a fake: parser, size caps, sha256 verification, the
 * entry-versus-package cross-check. Nothing here runs unless the user opened Browse or tapped Check for updates.
 */
class CatalogClient(private val transport: ExtTransport, private val isOnline: () -> Boolean = { true }, private val hostVersion: Int = Int.MAX_VALUE) {

    companion object {
        const val SCHEMA = "clackpad-catalog/1"
        const val INDEX_MAX_BYTES = 1024 * 1024
        const val MAX_ENTRIES = 500
        val STATUSES = setOf("official", "community", "fan-made")
        const val MAX_TAGS = 5
        const val MAX_TAG_LEN = 24
        private val ID = Regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
        private val SEMVER = Regex("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(-[0-9A-Za-z]+(\\.[0-9A-Za-z]+)*)?")
        private val SHA = Regex("[0-9a-f]{64}")

        /** "official" is only believable from the default source; a catalog the user pointed elsewhere is at most "community". */
        fun effectiveStatus(catalogUrl: String, status: String): String =
            if (status == "official" && catalogUrl != ExtensionStore.DEFAULT_CATALOG_URL) "community" else status

        /** Semver precedence, enough for "is the catalog's version newer than the installed one". */
        fun isNewer(candidate: String, installed: String): Boolean {
            fun core(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = core(candidate); val b = core(installed)
            for (i in 0 until 3) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
            val pa = candidate.substringAfter('-', ""); val pb = installed.substringAfter('-', "")
            return pb.isNotEmpty() && pa.isEmpty()   // 1.0.0 is newer than 1.0.0-beta
        }

        /** Parse an index.json. Entries that are malformed or need something this build lacks are skipped and counted. */
        fun parse(text: String, hostVersion: Int = Int.MAX_VALUE): CatalogResult {
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return CatalogResult.Unavailable
            if (root.optString("schema") != SCHEMA) return CatalogResult.Unavailable
            val arr = root.optJSONArray("extensions") ?: return CatalogResult.Unavailable
            val out = ArrayList<CatalogEntry>()
            var skipped = 0
            val seen = HashSet<String>()
            for (i in 0 until minOf(arr.length(), MAX_ENTRIES)) {
                val e = arr.optJSONObject(i)
                val entry = e?.let { entry(it) }
                if (entry == null || entry.minClackpad > hostVersion || !seen.add(entry.id)) { skipped++; continue }
                out += entry
            }
            if (arr.length() > MAX_ENTRIES) skipped += arr.length() - MAX_ENTRIES
            return CatalogResult.Ok(out, skipped)
        }

        private fun entry(e: JSONObject): CatalogEntry? {
            fun s(k: String, max: Int): String? = (e.opt(k) as? String)?.takeIf { it.isNotBlank() && it.length <= max && it.none { c -> c < ' ' } }
            val id = s("id", 64)?.takeIf { ID.matches(it) } ?: return null
            val version = s("version", 32)?.takeIf { SEMVER.matches(it) } ?: return null
            val name = s("name", 40) ?: return null
            val author = s("author", 60) ?: return null
            val desc = s("description", 140) ?: return null
            val url = s("package", 500)?.takeIf { ExtensionHttp.parseHttps(it) != null } ?: return null
            val sha = s("sha256", 64)?.lowercase()?.takeIf { SHA.matches(it) } ?: return null
            val status = s("status", 12)?.takeIf { it in STATUSES } ?: return null
            val pa = e.optJSONArray("permissions") ?: org.json.JSONArray()
            val perms = (0 until pa.length()).map { pa.opt(it) as? String ?: return null }
            if (perms.any { !ExtPerm.isKnown(it) }) return null
            val home = s("homepage", 200)?.takeIf { it.startsWith("https://") }
            val icon = s("icon", 500)?.takeIf { ExtensionHttp.parseHttps(it) != null }
            val min = (e.opt("minClackpad") as? Int) ?: 1
            // Optional listing fields: a bad value is dropped, never a reason to skip the entry.
            val category = (e.opt("category") as? String)?.takeIf { it in CatalogBrowse.CATEGORIES }
            val ta = e.optJSONArray("tags")
            val tags = if (ta == null) emptyList() else (0 until ta.length()).mapNotNull { i ->
                (ta.opt(i) as? String)?.takeIf { it.isNotBlank() && it.length <= MAX_TAG_LEN && it.none { c -> c < ' ' || c == '\u007f' } }
            }.distinctBy { it.lowercase() }.take(MAX_TAGS)
            val size = when (val v = e.opt("size")) { is Int -> v; is Long -> v.takeIf { it <= Int.MAX_VALUE }?.toInt(); else -> null }?.takeIf { it >= 0 }
            return CatalogEntry(id, name, version, author, desc, perms, url, sha, home, icon, status, e.optBoolean("noncommercial", false), min, category, tags, size)
        }
    }

    fun fetch(url: String): CatalogResult {
        if (ExtensionHttp.parseHttps(url) == null) return CatalogResult.Unavailable
        if (!isOnline()) return CatalogResult.Offline
        return when (val r = transport.get(url, INDEX_MAX_BYTES) {}) {
            is TransportResult.Ok -> parse(String(r.bytes, Charsets.UTF_8), hostVersion)
            is TransportResult.Failure -> if (r.kind == TransportResult.Kind.NO_NETWORK && !isOnline()) CatalogResult.Offline else CatalogResult.Unavailable
        }
    }

    /** Download an entry's package, check its sha256 against the catalog BEFORE unpacking, then check it matches the entry. */
    fun download(entry: CatalogEntry, onProgress: (Long) -> Unit = {}): DownloadResult {
        val r = transport.get(entry.packageUrl, ExtensionLimits.PACKAGE_MAX_BYTES, onProgress)
        if (r is TransportResult.Failure) return DownloadResult.Failed(r.kind)
        val bytes = (r as TransportResult.Ok).bytes
        if (sha256Hex(bytes) != entry.sha256) return DownloadResult.HashMismatch
        return when (val p = ExtensionPackageReader.read(bytes, hostVersion)) {
            is PackageResult.Rejected -> DownloadResult.Rejected(p.issues)
            is PackageResult.Ok -> {
                val m = p.pkg.manifest
                if (m.id != entry.id || m.version != entry.version || !entry.permissions.containsAll(m.permissions)) DownloadResult.EntryMismatch
                else DownloadResult.Ok(p.pkg)
            }
        }
    }

    /** Install-from-link: the user pasted [url]. No catalog, no expected hash: the UI shows size + sha256 and a stronger warning. */
    fun downloadLink(url: String, onProgress: (Long) -> Unit = {}): DownloadResult {
        if (ExtensionHttp.parseHttps(url) == null) return DownloadResult.Failed(TransportResult.Kind.BAD_URL)
        if (!isOnline()) return DownloadResult.Failed(TransportResult.Kind.NO_NETWORK)
        return when (val r = transport.get(url, ExtensionLimits.PACKAGE_MAX_BYTES, onProgress)) {
            is TransportResult.Failure -> DownloadResult.Failed(r.kind)
            is TransportResult.Ok -> when (val p = ExtensionPackageReader.read(r.bytes, hostVersion)) {
                is PackageResult.Rejected -> DownloadResult.Rejected(p.issues)
                is PackageResult.Ok -> DownloadResult.Ok(p.pkg)
            }
        }
    }
}
