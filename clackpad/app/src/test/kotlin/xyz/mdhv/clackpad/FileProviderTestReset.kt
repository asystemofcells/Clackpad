package xyz.mdhv.clackpad

/**
 * `androidx.core.content.FileProvider` keeps its parsed `<paths>` roots in a static map keyed by authority, and Robolectric
 * gives every test its own data directory. A test that follows another one that touched the provider in the same JVM then
 * resolves its file against the previous test's roots ("Failed to find configured root"). Call this first in any test that
 * hands a FileProvider uri out.
 */
object FileProviderTestReset {
    fun clear() {
        runCatching {
            val f = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            f.isAccessible = true
            (f.get(null) as MutableMap<*, *>).clear()
        }
    }
}
