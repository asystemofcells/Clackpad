package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Deterministic mutation helpers for the input-hardening tests (round 30). Every generator takes a seed or an
 * explicit [Random], so a failure reproduces from the fixed seed; nothing here touches the clock or the network.
 */
object FuzzKit {
    const val SEED = 0xC1ACL

    fun rng(salt: Int = 0) = Random(SEED + salt)

    fun randomBytes(r: Random, n: Int) = ByteArray(n).also { r.nextBytes(it) }

    /** Every proper prefix of [b] at [step] spacing (step 1 = every offset). */
    fun truncations(b: ByteArray, step: Int = 1): Sequence<ByteArray> =
        (0 until b.size step step).asSequence().map { b.copyOf(it) }

    /** [count] copies of [b] with one byte changed. */
    fun flips(b: ByteArray, r: Random, count: Int): Sequence<ByteArray> = (0 until count).asSequence().map {
        b.copyOf().also { c -> if (c.isNotEmpty()) { val i = r.nextInt(c.size); c[i] = (c[i].toInt() xor (1 + r.nextInt(255))).toByte() } }
    }

    fun nestedArrays(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
    fun nestedObjects(depth: Int): String {
        val sb = StringBuilder(); repeat(depth) { sb.append("{\"a\":") }; sb.append("1"); repeat(depth) { sb.append('}') }; return sb.toString()
    }

    fun hugeString(chars: Int, c: Char = 'a') = String(CharArray(chars) { c })

    /** Strings that have broken text code before: lone surrogates, bidi marks, NULs, 4-byte emoji, BOM, line separators. */
    val NASTY_STRINGS = listOf(
        "", " ", "\u0000", "a\u0000b", "\uD800", "\uDC00", "x\uD83Dy", "😀", "😀".repeat(500),
        "‮evil‬", "‏‎", "﻿bom", "  ", "\r\n\r\n", "\t", "..", "../../etc/passwd", "a/../b",
        "CON", "NUL", "aux.txt", "\u007F", "é".repeat(300), "é".repeat(200), "{{", "}}", "{{{{a}}}}", "\\", "%00", "%zz",
    )

    /** Odd JSON scalars/containers to put where a typed value is expected. */
    val WRONG_TYPES: List<Any?> = listOf(
        null, org.json.JSONObject.NULL, true, false, 0, -1, Int.MAX_VALUE, Long.MIN_VALUE, 1.5, Double.MAX_VALUE, "", "x", "1e999",
        org.json.JSONArray(), org.json.JSONObject(), org.json.JSONArray("[[]]"), org.json.JSONArray("[1,\"a\",null]"),
    )

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val b = ByteArrayOutputStream()
        ZipOutputStream(b).use { z -> for ((n, d) in entries) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() } }
        return b.toByteArray()
    }

    /** Runs [body] on a thread; fails if it does not finish in [ms] (a hang) or throws anything at all. */
    fun <T> within(ms: Long, what: String, body: () -> T): T {
        var out: Result<T>? = null
        val t = Thread(null, { out = runCatching(body) }, "fuzz", 1L shl 20)   // the keyboard's own default-ish stack, not the generous JUnit one
        t.isDaemon = true
        t.start(); t.join(ms)
        if (t.isAlive) throw AssertionError("$what: still running after ${ms}ms (hang)")
        val r = out ?: throw AssertionError("$what: died with an Error")
        return r.getOrElse { throw AssertionError("$what: threw $it", it) }
    }
}
