package com.smartiptv.multiplayer.caption

import org.junit.Assert.assertEquals
import org.junit.Test

/** Token ids must match the reference SentencePiece library (vectors made with it). */
class SentencePieceTest {
    private fun res(name: String) = javaClass.getResource("/caption/$name")!!.readText(Charsets.UTF_8)
    private val sp by lazy { SentencePiece(res("vocab.tsv").lines().filter { it.isNotEmpty() }) }

    @Test fun matchesReferenceTokenizer() {
        val rows = res("tokvec.tsv").lines().filter { it.isNotEmpty() }
        var ok = 0
        val bad = ArrayList<String>()
        for (r in rows) {
            val (text, ids) = r.split('\t')
            val want = ids.split(' ').map(String::toInt)
            val got = sp.encode(text.replace("\\t", "\t")).toList()
            if (got == want) ok++ else bad += "$text\n  want $want\n  got  $got"
        }
        assertEquals(bad.joinToString("\n"), rows.size, ok)
    }

    @Test fun decodesBack() {
        val ids = sp.encode("Mari keluar dari sini sebelum polis muncul.")
        assertEquals("Mari keluar dari sini sebelum polis muncul.", sp.decode(ids))
    }
}
