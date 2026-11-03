package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Shared fixtures for the extension tests: a rich valid manifest, zips (well formed and hostile), and a fake env. */
object ExtTestKit {
    /** The SDK starter's real 64x64 icon when run from clackpad/app; a bare PNG header otherwise (enough for the magic-byte check). */
    val PNG: ByteArray = File("../extensions-sdk/templates/hello/icon.png").takeIf { it.isFile }?.readBytes()
        ?: byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 0)

    /** Uses every contribution kind, every action type and every permission; the golden "valid" manifest. */
    fun fullManifest(): JSONObject = JSONObject("""
    {
      "schema":"clackpad-extension/1","id":"com.example.full","name":"Full","version":"1.2.3-beta.1","author":"Ann",
      "homepage":"https://example.com","license":"MIT","description":"Everything at once","minClackpad":10,"icon":"icon.png",
      "permissions":["typed:read","clipboard","notes:write","folder:write","uri:obsidian","uri:https","net:api.example.com","suggestions:surface"],
      "config":[
        {"key":"vault","type":"text","label":"Vault","default":"Main","maxLength":40},
        {"key":"dir","type":"folder","label":"Vault folder"},
        {"key":"on","type":"toggle","label":"On","default":true},
        {"key":"mode","type":"choice","label":"Mode","default":"a","options":[{"value":"a","label":"A"},{"value":"b","label":"B"}]},
        {"key":"size","type":"number","label":"Size","default":3,"min":1,"max":5},
        {"key":"tint","type":"color","label":"Tint","default":"#336699"}
      ],
      "contributes":{
        "theme":[{"file":"themes/dusk.json"}],
        "settingsPage":{"title":"More","fields":[{"key":"extra","type":"text","label":"Extra"}]},
        "action":[
          {"id":"ins","type":"insertText","label":"Insert","template":"[{{typed}}] {{config.vault}} {{date}}","quick":true},
          {"id":"obs","type":"openUri","label":"Obsidian","uriTemplate":"obsidian://new?vault={{config.vault}}&name={{title}}&content={{typed}}"},
          {"id":"save","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{typed}}\n","mode":"append"},
          {"id":"shr","type":"share","template":"{{selection}}","subject":"From {{config.vault}}"},
          {"id":"cpy","type":"copyToClipboard","template":"{{clipboard}} {{param.x}}"},
          {"id":"pg","type":"launchExtensionPage","page":"pages/a.html"}
        ],
        "toolsTab":[{"id":"t","title":"Full","icon":"F","ui":[
          {"type":"text","text":"Hi","style":"title"},
          {"type":"button","label":"Go","action":"ins","primary":true},
          {"type":"row","children":[{"type":"button","label":"A","action":"obs"},{"type":"button","label":"B","action":"save"}]},
          {"type":"list","items":[{"label":"One","action":"shr"},{"label":"Two","action":"cpy","params":{"x":"2"}}]},
          {"type":"field","config":"vault","label":"Vault"},
          {"type":"divider"}
        ]}],
        "suggestionSurface":[{"surface":"frets","fontSize":12,"colorRole":"accent","maxCandidates":3,"placement":[0,1],"gesture":"both","showOnLandscape":false,"acceptSource":"host"}]
      },
      "i18n":{"es":{"name":"Completa","description":"Todo a la vez"}}
    }""")

    fun minimalManifest(id: String = "com.example.min", version: String = "1.0.0", perms: List<String> = emptyList()): JSONObject =
        JSONObject("""{"schema":"clackpad-extension/1","id":"$id","name":"Min","version":"$version","author":"A","description":"d","minClackpad":1,
        "permissions":${JSONArray(perms)},
        "contributes":{"action":[{"id":"hi","type":"insertText","template":"hi"}],"toolsTab":[{"id":"t","title":"Min","icon":"M","ui":[{"type":"button","label":"Hi","action":"hi"}]}]}}""")

    fun parse(o: JSONObject, host: Int = 100) = ExtensionManifestParser.parse(o.toString(), host)

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val b = ByteArrayOutputStream()
        ZipOutputStream(b).use { z -> for ((n, d) in entries) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() } }
        return b.toByteArray()
    }

    fun packageBytes(manifest: JSONObject = fullManifest(), extra: Map<String, ByteArray> = emptyMap()): ByteArray {
        val files = LinkedHashMap<String, ByteArray>()
        files["extension.json"] = manifest.toString().toByteArray()
        if (manifest.has("icon")) files[manifest.getString("icon")] = PNG
        files["themes/dusk.json"] = """{"format":"clackpad-theme/1","id":"dusk","name":"Dusk","palette":{"accent":"#FFA43D"}}""".toByteArray()
        files["pages/a.html"] = "<!doctype html><html><head></head><body>a</body></html>".toByteArray()
        files.putAll(extra)
        return zip(*files.map { it.key to it.value }.toTypedArray())
    }

    fun readOk(bytes: ByteArray, host: Int = 100): ExtensionPackage =
        (ExtensionPackageReader.read(bytes, host) as? PackageResult.Ok)?.pkg ?: error("expected Ok: " + (ExtensionPackageReader.read(bytes, host) as PackageResult.Rejected).issues)

    /** A zip written by hand so a test controls what the central directory says (symlink bits, lying sizes). */
    class RawEntry(val name: String, val data: ByteArray, val declaredSize: Long = data.size.toLong(), val unixMode: Int = 0x81A4, val deflate: Boolean = false)

    fun rawZip(entries: List<RawEntry>): ByteArray {
        val out = ByteArrayOutputStream()
        val cd = ByteArrayOutputStream()
        fun le16(o: ByteArrayOutputStream, v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF) }
        fun le32(o: ByteArrayOutputStream, v: Long) { le16(o, (v and 0xFFFF).toInt()); le16(o, ((v shr 16) and 0xFFFF).toInt()) }
        for (e in entries) {
            val crc = CRC32().apply { update(e.data) }.value
            val stored = if (e.deflate) {
                val d = Deflater(Deflater.DEFAULT_COMPRESSION, true); d.setInput(e.data); d.finish()
                val buf = ByteArray(e.data.size + 1024); val n = d.deflate(buf); buf.copyOf(n)
            } else e.data
            val name = e.name.toByteArray()
            val offset = out.size().toLong()
            le32(out, 0x04034b50); le16(out, 20); le16(out, 0x0800); le16(out, if (e.deflate) 8 else 0); le16(out, 0); le16(out, 0x21)
            le32(out, crc); le32(out, stored.size.toLong()); le32(out, e.declaredSize); le16(out, name.size); le16(out, 0)
            out.write(name); out.write(stored)
            le32(cd, 0x02014b50); le16(cd, (3 shl 8) or 20); le16(cd, 20); le16(cd, 0x0800); le16(cd, if (e.deflate) 8 else 0); le16(cd, 0); le16(cd, 0x21)
            le32(cd, crc); le32(cd, stored.size.toLong()); le32(cd, e.declaredSize); le16(cd, name.size); le16(cd, 0); le16(cd, 0); le16(cd, 0); le16(cd, 0)
            le32(cd, e.unixMode.toLong() shl 16); le32(cd, offset); cd.write(name)
        }
        val cdOff = out.size().toLong()
        out.write(cd.toByteArray())
        le32(out, 0x06054b50); le16(out, 0); le16(out, 0); le16(out, entries.size); le16(out, entries.size); le32(out, cd.size().toLong()); le32(out, cdOff); le16(out, 0)
        return out.toByteArray()
    }

    class FakeEnv : ExtActionEnv {
        var clip: String? = "clip-text"
        var now = 1_767_225_600_000L   // 2026-01-01 00:00:00 UTC
        val inserted = ArrayList<String>(); val uris = ArrayList<String>(); val copied = ArrayList<String>()
        val shared = ArrayList<Pair<String, String>>(); val pages = ArrayList<Pair<String, String>>()
        class Save(val folder: String, val name: String, val content: String, val append: Boolean)
        val saves = ArrayList<Save>()
        var ok = true
        override fun clipboardText() = clip
        override fun insertText(text: String): Boolean { inserted += text; return ok }
        override fun openUri(uri: String): Boolean { uris += uri; return ok }
        override fun saveToFolder(folderUri: String, fileName: String, content: String, append: Boolean): Boolean { saves += Save(folderUri, fileName, content, append); return ok }
        override fun share(text: String, subject: String): Boolean { shared += text to subject; return ok }
        override fun copy(text: String): Boolean { copied += text; return ok }
        override fun launchPage(extId: String, page: String): Boolean { pages += extId to page; return ok }
        val settingsOpened = ArrayList<String>()
        override fun openSettings(extId: String): Boolean { settingsOpened += extId; return ok }
        override fun nowMillis() = now
    }

    fun live(manifest: JSONObject = fullManifest(), config: Map<String, String> = emptyMap()): ExtensionRegistry.Live {
        val m = parse(manifest).manifest ?: error("bad fixture: " + parse(manifest).issues)
        val cfg = LinkedHashMap<String, String>(); m.config.forEach { f -> f.default?.let { cfg[f.key] = it } }; cfg.putAll(config)
        return ExtensionRegistry.Live(m.id, "fan-made", m, cfg, emptyList())
    }

    fun tmp(): File = java.nio.file.Files.createTempDirectory("ext-test").toFile().also { it.deleteOnExit() }
}
