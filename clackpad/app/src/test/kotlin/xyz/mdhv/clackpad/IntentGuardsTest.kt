package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IntentGuardsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `the smart-action and keyboard link schemes pass`() {
        for (u in listOf(
            "tel:+15551234567", "mailto:a@b.co", "geo:0,0?q=221B%20Baker%20Street", "https://wa.me/15551234567",
            "https://t.me/someone", "https://signal.me/#p/+15551234567", "sms:+15551234567", "smsto:+1555",
            "content://com.android.calendar/time/", "HTTPS://example.com", "market://details?id=xyz.mdhv.clackpad",
        )) assertTrue(u, IntentGuards.isSafeViewUri(u))
    }

    @Test fun `dangerous or malformed uris are refused`() {
        for (u in listOf(
            null, "", "intent:#Intent;component=a/b;end", "javascript:alert(1)", "file:///data/data/xyz.mdhv.clackpad/shared_prefs/x.xml",
            "content://com.android.contacts/contacts", "content://com.android.calendar.evil/x", "android-app://x", "data:text/html,hi",
            "noscheme", "https", ":nope", "https://a.b/\nHeader: x", "tel:1\u0000", "https://" + "a".repeat(IntentGuards.MAX_VIEW_URI),
        )) assertFalse(u.toString(), IntentGuards.isSafeViewUri(u))
    }

    @Test fun `isInside rejects dot-dot, siblings that share a prefix, and the directory itself`() {
        val gifs = tmp.newFolder("gifs")
        val sibling = tmp.newFolder("gifs-evil")
        val inside = File(gifs, "a.gif").apply { writeText("x") }
        val sneaky = File(sibling, "b.gif").apply { writeText("x") }
        assertTrue(IntentGuards.isInside(gifs, inside))
        assertFalse("shared prefix is not inside", IntentGuards.isInside(gifs, sneaky))
        assertFalse(IntentGuards.isInside(gifs, File(gifs, "../gifs-evil/b.gif")))
        assertFalse(IntentGuards.isInside(gifs, File(gifs, "../../etc/passwd")))
        assertFalse("the directory is not inside itself", IntentGuards.isInside(gifs, gifs))
    }

    @Test fun `isInside follows symlinks out of the directory`() {
        val dir = tmp.newFolder("stickers")
        val outside = tmp.newFile("secret.txt")
        val link = File(dir, "link.png")
        try { java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath()) } catch (e: Exception) { return }   // no symlinks here
        assertFalse(IntentGuards.isInside(dir, link))
    }

    @Test fun `bounded read returns text under the cap and null past it`() {
        assertEquals("héllo", IntentGuards.readTextBounded(ByteArrayInputStream("héllo".toByteArray()), 64))
        assertEquals("", IntentGuards.readTextBounded(ByteArrayInputStream(ByteArray(0)), 64))
        assertEquals("a".repeat(64), IntentGuards.readTextBounded(ByteArrayInputStream("a".repeat(64).toByteArray()), 64))
        assertNull(IntentGuards.readTextBounded(ByteArrayInputStream("a".repeat(65).toByteArray()), 64))
    }

    @Test fun `bounded read stops reading an endless stream instead of exhausting memory`() {
        var served = 0L
        val endless = object : InputStream() {
            override fun read(): Int { served++; return 'a'.code }
            override fun read(b: ByteArray, off: Int, len: Int): Int { served += len; java.util.Arrays.fill(b, off, off + len, 'a'.code.toByte()); return len }
        }
        assertNull(IntentGuards.readTextBounded(endless))
        assertTrue("stopped near the cap, served $served", served <= IntentGuards.MAX_CONFIG_BYTES + 32 * 1024)
    }

    @Test fun `own private files are refused but external paths are not`() {
        val data = tmp.newFolder("data", "xyz.mdhv.clackpad")
        val prefs = File(data, "shared_prefs/clackpad_prefs.xml")
        assertTrue(IntentGuards.isOwnPrivateFile(data, "file", prefs.path))
        assertTrue(IntentGuards.isOwnPrivateFile(data, "FILE", File(data, "files/notes/a.md").path))
        assertFalse(IntentGuards.isOwnPrivateFile(data, "file", "/storage/emulated/0/Download/a.md"))
        assertFalse("content uris are the sender's grant, not our file system", IntentGuards.isOwnPrivateFile(data, "content", prefs.path))
        assertFalse(IntentGuards.isOwnPrivateFile(data, "file", null))
        assertFalse(IntentGuards.isOwnPrivateFile(data, null, prefs.path))
    }
}
