package xyz.mdhv.clackpad

/**
 * CLACKPAD EXTENSIONS: the permission vocabulary. A manifest may declare only these; any other string is rejected
 * (ExtensionManifestParser), so an extension can never ask for something the host does not know how to explain to the
 * user. Installing grants nothing: an extension installs DISABLED and its permissions are listed at install and again
 * in its detail screen. docs/EXTENSIONS.md has the table the developer reads.
 */
object ExtPerm {
    const val TYPED_READ = "typed:read"
    const val CLIPBOARD = "clipboard"
    const val NOTES_WRITE = "notes:write"
    const val FOLDER_WRITE = "folder:write"
    const val SUGGESTIONS_SURFACE = "suggestions:surface"
    private const val URI_PREFIX = "uri:"
    private const val NET_PREFIX = "net:"

    val FIXED = listOf(TYPED_READ, CLIPBOARD, NOTES_WRITE, FOLDER_WRITE, SUGGESTIONS_SURFACE)

    fun isKnown(p: String): Boolean =
        p in FIXED || (p.startsWith(URI_PREFIX) && p.removePrefix(URI_PREFIX) in ExtensionLimits.URI_SCHEMES) ||
            (p.startsWith(NET_PREFIX) && p.length > NET_PREFIX.length)

    fun uri(scheme: String) = "$URI_PREFIX$scheme"
    fun net(host: String) = "$NET_PREFIX$host"

    /** The hosts a manifest may fetch from in a sandboxed page ([ExtensionPageBridge] proxies every request). */
    fun netHosts(perms: Collection<String>): Set<String> =
        perms.filter { it.startsWith(NET_PREFIX) }.map { it.removePrefix(NET_PREFIX) }.toSet()

    /** Plain-language line for the install dialog and the detail screen, as a string resource plus its argument. */
    fun describe(p: String): Pair<Int, String?> = when {
        p == TYPED_READ -> R.string.ext_perm_typed to null
        p == CLIPBOARD -> R.string.ext_perm_clipboard to null
        p == NOTES_WRITE -> R.string.ext_perm_notes to null
        p == FOLDER_WRITE -> R.string.ext_perm_folder to null
        p == SUGGESTIONS_SURFACE -> R.string.ext_perm_suggestions to null
        p.startsWith(URI_PREFIX) -> R.string.ext_perm_uri to p.removePrefix(URI_PREFIX)
        p.startsWith(NET_PREFIX) -> R.string.ext_perm_net to p.removePrefix(NET_PREFIX)
        else -> R.string.ext_perm_unknown to p
    }

    /** Permissions that deserve the stronger (amber) treatment in the UI: they read what the user types or leave the device. */
    fun isSensitive(p: String): Boolean = p == TYPED_READ || p == CLIPBOARD || p.startsWith(NET_PREFIX) || p.startsWith(URI_PREFIX)
}
