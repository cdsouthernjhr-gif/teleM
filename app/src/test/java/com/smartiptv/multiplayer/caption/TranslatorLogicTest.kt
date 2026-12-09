package com.smartiptv.multiplayer.caption

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatorLogicTest {
    @Test fun greedyStopsAtEosAndBansRepeatedTrigrams() {
        // A "model" that always prefers 5, then 6, then 7: without the ban it would loop 5 5 5 ...
        val tokens = Greedy.decode(maxNew = 10) { seq ->
            FloatArray(8).also { it[5] = 3f; it[6] = 2f; it[7] = 1f; if (seq.size > 6) it[Greedy.EOS] = 9f }
        }
        // 5 5 then "5 5 5" is banned → 6; "5 5 6" would repeat after "5 5" → 6 banned, 7 ...
        for (i in 0..tokens.size - 3) for (j in i + 1..tokens.size - 3)
            assertFalse("repeated trigram in ${tokens.toList()}", tokens.copyOfRange(i, i + 3).contentEquals(tokens.copyOfRange(j, j + 3)))
        assertEquals(6, tokens.size)
        assertArrayEquals(intArrayOf(), Greedy.decode(5) { FloatArray(3).also { it[Greedy.EOS] = 1f } })
    }

    @Test fun sentencesSplitAndComplete() {
        assertEquals(listOf("Drop it!", "Now.", "Where are you going"), Sentences.split("Drop it! Now. Where are you going"))
        assertTrue(Sentences.isComplete("He said \"run.\""))
        assertTrue(Sentences.isComplete("Really?"))
        assertFalse(Sentences.isComplete("I told you not to"))
    }

    @Test fun assemblerJoinsFragmentsIntoSentences() {
        val a = SentenceAssembler(flushAfterMs = 2_500)
        assertEquals("Get down. ", a.add("Get down. I told you not to", 0) + " ")
        assertTrue(a.hasPending)
        assertEquals("", a.flush(1_000))
        assertEquals("I told you not to come back here.", a.add("come back here.", 1_500))
        assertFalse(a.hasPending)
        assertEquals("", a.add("Wait for", 2_000))
        assertEquals("Wait for", a.flush(4_600))
        a.add("Hello there", 5_000)
        assertEquals("Hello there", a.flush(5_001, force = true))
        a.add("gone", 6_000); a.clear()
        assertFalse(a.hasPending)
    }
}
