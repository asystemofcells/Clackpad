package xyz.mdhv.clackpad

import android.content.Context

/** [ThemeSink] default: an extension's theme pack becomes a [ThemeRegistry] entry owned by that extension. */
object RegistryThemeSink : ThemeSink {
    override fun register(extId: String, packJson: String) {
        val pack = ThemeParser.parseJson(packJson).pack ?: return
        ThemeRegistry.register(pack, ThemeSource.EXTENSION, extId)
    }
    override fun unregister(extId: String) { ThemeRegistry.unregisterOwner(extId) }
}

/**
 * Brings this process's [ThemeRegistry] in line with the extension snapshot file ([ExtensionRegistry]), the same
 * channel every other contribution reaches the keyboard by. The app writes the snapshot (it carries each enabled
 * extension's theme JSON) and registers through [RegistryThemeSink]; a keyboard process that started later, or lives
 * apart from Settings, learns of the themes here, and forgets those of an extension that was disabled, removed or put
 * in safe mode. Cheap: one `stat` of the snapshot, and nothing more until its stamp changes.
 */
object ExtensionThemes {
    @Volatile private var syncedGeneration = -1

    @Synchronized fun sync(context: Context) {
        ExtensionRegistry.attach(context.applicationContext?.filesDir ?: context.filesDir)
        ExtensionRegistry.refreshIfChanged()
        val gen = ExtensionRegistry.generation
        if (gen == syncedGeneration) return
        syncedGeneration = gen
        val want = ExtensionRegistry.themes()
        val owners = want.map { it.extId }.toSet()
        for (e in ThemeRegistry.all()) if (e.source == ThemeSource.EXTENSION && e.owner !in owners) ThemeRegistry.unregisterOwner(e.owner)
        for (t in want) {
            val pack = ThemeParser.parseJson(t.packJson).pack ?: continue
            val cur = ThemeRegistry.get(pack.id)
            if (cur == null || cur.source != ThemeSource.EXTENSION || cur.pack != pack) ThemeRegistry.register(pack, ThemeSource.EXTENSION, t.extId)
        }
    }

    fun resetForTest() { syncedGeneration = -1 }
}
