package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONObject

/** Installs the TEST-ONLY fixture extension (src/test/resources/fretsfixture) into a temp store and points the registry at it. */
object FretFixture {
    const val ID = "test.fixture.frets"

    fun manifest(mod: (JSONObject) -> Unit = {}): JSONObject {
        val text = FretFixture::class.java.getResourceAsStream("/fretsfixture/extension.json")!!.bufferedReader().readText()
        return JSONObject(text).also(mod)
    }

    fun surface(m: JSONObject): JSONObject = m.getJSONObject("contributes").getJSONArray("suggestionSurface").getJSONObject(0)

    /** Installs and ENABLES the fixture with [mod] applied to its manifest; the registry then reads the store's snapshot. */
    fun enable(root: File, mod: (JSONObject) -> Unit = {}): ExtensionStore {
        val store = ExtensionStore(File(root, "extensions"), MemoryExtPrefs(), hostVersion = 100)
        val out = store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(manifest(mod))), ExtSource.SIDELOAD, "sideloaded")
        check(out is InstallOutcome.Installed) { "fixture did not install: $out" }
        store.setEnabled(ID, true)
        ExtensionRegistry.resetForTest()
        ExtensionRegistry.setSource(FileSnapshotSource(store.snapshotPath()))
        ExtensionRegistry.refreshIfChanged()
        return store
    }
}
