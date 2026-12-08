package com.smartiptv.multiplayer.caption

/** One Whisper result: language and (noSpeechProbability, text) per segment. */
data class Transcript(val lang: String, val segments: List<Pair<Float, String>>)

/** Cleans Whisper output for display. Pure functions, unit-tested. */
object CaptionText {
    private val tag = Regex("""[\[(（【*♪][^\])）】*♪]{0,40}[\])）】*♪]""")
    private val dash = Regex("""(^|\s)[-–—]\s+""")
    private val space = Regex("""\s+""")

    /**
     * Phrases Whisper is known to invent over silence or music (it learnt them from video
     * credits). Only dropped when the whole caption is just that phrase.
     */
    private val hallucinations = listOf(
        "terima kasih kerana menonton", "terima kasih telah menonton", "terima kasih sudah menonton",
        "terima kasih", "jangan lupa subscribe", "sila langgan", "like dan subscribe",
        "thank you for watching", "thanks for watching", "thank you", "please subscribe",
        "like and subscribe", "subscribe to my channel", "subtitles by the amara.org community",
        "sari kata oleh", "terjemahan oleh", "you", "bye", "the end", "tamat", ".",
    )

    /** Credit lines from subtitled videos that Whisper reproduces; any segment containing one is dropped. */
    private val credits = listOf(
        "редактор субтитров", "субтитры", "корректор", "продолжение следует", "amara.org", "subtitles by",
        "subtitled by", "sari kata oleh", "terjemahan oleh", "字幕", "請不吝點贊", "订阅",
    )

    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N} ]"""), "").trim()

    /** True if Whisper only heard music / noise in this transcript (e.g. "[MUSIC]", "♪"). */
    fun isMusicOnly(t: Transcript): Boolean {
        val raw = t.segments.joinToString(" ") { it.second }
        return raw.isNotBlank() && clean(raw).isEmpty() && (tag.containsMatchIn(raw) || raw.contains('♪'))
    }

    /** Display text for [t], or "" when there is nothing worth showing. */
    fun render(t: Transcript): String {
        val parts = t.segments.mapNotNull { (noSpeech, text) ->
            val c = clean(text)
            when {
                c.isEmpty() || isSoundLabel(c) -> null
                credits.any { c.contains(it, ignoreCase = true) } -> null
                isHallucination(c) && noSpeech > 0.2f -> null
                isHallucination(c) && t.segments.size == 1 && c.length < 30 -> null
                else -> c
            }
        }
        return cutLoop(collapseRepeats(parts.joinToString(" "))).trim()
    }

    fun clean(s: String): String =
        s.replace(tag, " ").replace(dash, " ").replace('♪', ' ').replace(space, " ").trim()

    fun isHallucination(s: String): Boolean {
        val n = norm(s)
        return n.isEmpty() || hallucinations.any { it == n || norm(it) == n } || isSoundLabel(s)
    }

    /** "ТРЕВОЖНАЯ МУЗЫКА", "UPBEAT MUSIC": short all-capital sound descriptions, not speech. */
    fun isSoundLabel(s: String): Boolean {
        val letters = s.filter(Char::isLetter)
        val words = s.split(' ').count { it.isNotBlank() }
        return letters.length >= 4 && words <= 4 && letters.all { it.isUpperCase() } && s.none(Char::isDigit)
    }

    /**
     * Removes the loops Whisper falls into on music or unclear audio: a phrase of up to three
     * words repeated three or more times ("baik baik baik"), a longer phrase repeated even
     * twice ("our biggest assets are people. our biggest assets are people."), and a word
     * glued to itself ("AliveAliveAlive").
     */
    fun collapseRepeats(s: String): String {
        var words = s.split(' ').filter { it.isNotEmpty() }.map { it.replace(glued, "\$1\$2") }
        var changed = true
        while (changed) {
            changed = false
            loop@ for (n in 1..20) {
                val minReps = if (n >= 4) 2 else 3
                var i = 0
                while (i + minReps * n <= words.size) {
                    val gram = words.subList(i, i + n).map(::key)
                    var reps = 1
                    while (i + (reps + 1) * n <= words.size &&
                        words.subList(i + reps * n, i + (reps + 1) * n).map(::key) == gram) reps++
                    if (reps >= minReps) {
                        words = words.subList(0, i + n) + words.subList(i + reps * n, words.size)
                        changed = true
                        break@loop
                    }
                    i++
                }
            }
        }
        return words.joinToString(" ")
    }

    /**
     * A long caption made of few distinct words is a loop with small variations
     * ("so all the men, the people ... so all the men, the people who ..."): keep it only up to
     * where a 4-word phrase starts repeating.
     */
    fun cutLoop(s: String): String {
        val words = s.split(' ').filter { it.isNotEmpty() }
        if (words.size < 24) return s
        val keys = words.map(::key)
        if (keys.toSet().size.toFloat() / keys.size > 0.5f) return s
        val seen = HashSet<List<String>>()
        for (i in 0..keys.size - 4) {
            val g = keys.subList(i, i + 4)
            if (!seen.add(g)) return words.subList(0, i).joinToString(" ").trimEnd(',', ' ') + "…"
        }
        return s
    }

    private val glued = Regex("""^(\p{L}{3,}?)\1{2,}(\p{P}*)$""")

    private fun key(w: String) = w.lowercase().trim(',', '.', '!', '?', '-', '…')
}

/**
 * Whisper detects the language for each chunk on its own, and on short noisy chunks it
 * wanders (Malay heard as Indonesian, a jingle as German). Once one language wins three of
 * the last five chunks it is used for the following chunks; every sixth chunk is detected
 * again and two disagreements in a row unlock it (the channel switched language).
 */
class LanguageLock(private val window: Int = 5, private val need: Int = 3, private val probeEvery: Int = 6) {
    private val recent = ArrayDeque<String>()
    var locked: String? = null
        private set
    private var sinceProbe = 0
    private var strikes = 0
    private var probing = false

    /** Language to pass to Whisper for the next chunk ("auto" = detect). */
    fun next(): String {
        val l = locked ?: return "auto".also { probing = false }
        sinceProbe++
        probing = sinceProbe >= probeEvery
        if (probing) sinceProbe = 0
        return if (probing) "auto" else l
    }

    fun onResult(lang: String) {
        if (lang.isEmpty()) return
        val l = locked
        if (l == null) {
            recent.addLast(lang)
            while (recent.size > window) recent.removeFirst()
            val (best, n) = recent.groupingBy { it }.eachCount().maxByOrNull { it.value }?.toPair() ?: return
            if (n >= need) { locked = best; sinceProbe = 0; strikes = 0 }
        } else if (probing) {
            if (lang == l) strikes = 0
            else if (++strikes >= 2) { locked = null; strikes = 0; recent.clear(); recent.addLast(lang) }
        }
    }

    fun reset() { recent.clear(); locked = null; sinceProbe = 0; strikes = 0; probing = false }
}
