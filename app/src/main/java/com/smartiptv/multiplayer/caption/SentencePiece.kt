package com.smartiptv.multiplayer.caption

import java.io.File
import java.text.Normalizer

/**
 * Minimal SentencePiece *unigram* tokenizer (the one T5 uses), enough for caption text.
 * Vocabulary: one line per piece, "piece \t score \t type" (exported from spiece.model).
 * Encoding is the standard Viterbi search over the pieces' log-probabilities; text is
 * normalised with NFKC and whitespace is collapsed, as T5's nmt_nfkc normaliser does.
 */
class SentencePiece(lines: List<String>) {
    private val pieces = ArrayList<String>(lines.size)
    private val scores = FloatArray(lines.size)
    private val types = IntArray(lines.size)
    private val ids = HashMap<String, Int>(lines.size * 2)
    private val maxLen: Int
    private val maxScore: Float
    private val unkScore: Float
    val unkId: Int

    init {
        var maxL = 1
        var maxS = -Float.MAX_VALUE
        var minS = Float.MAX_VALUE
        var unk = 2
        lines.forEachIndexed { i, line ->
            val p = line.split('\t')
            pieces += p[0]
            scores[i] = p[1].toFloat()
            types[i] = p[2].toInt()
            when (types[i]) {
                NORMAL -> {
                    ids[p[0]] = i
                    maxL = maxOf(maxL, p[0].length)
                    maxS = maxOf(maxS, scores[i]); minS = minOf(minS, scores[i])
                }
                USER_DEFINED -> { ids[p[0]] = i; maxL = maxOf(maxL, p[0].length) }
                UNKNOWN -> unk = i
            }
        }
        maxLen = maxL
        maxScore = maxS
        unkScore = minS - 10f
        unkId = unk
    }

    val size get() = pieces.size

    fun normalize(text: String): String {
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(WS, " ")
        return if (t.isEmpty()) "" else SPACE + t.replace(' ', SPACE)
    }

    /** Token ids of [text] (no end-of-sequence id). */
    fun encode(text: String): IntArray {
        val s = normalize(text)
        val n = s.length
        if (n == 0) return IntArray(0)
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1)
        val via = IntArray(n + 1)
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var single = false
            for (len in 1..minOf(maxLen, n - i)) {
                val id = ids[s.substring(i, i + len)] ?: continue
                val sc = if (types[id] == USER_DEFINED) len * maxScore - 0.1f else scores[id]
                if (len == 1) single = true
                val v = best[i] + sc
                if (v > best[i + len]) { best[i + len] = v; from[i + len] = i; via[i + len] = id }
            }
            if (!single) {
                val v = best[i] + unkScore
                if (v > best[i + 1]) { best[i + 1] = v; from[i + 1] = i; via[i + 1] = unkId }
            }
        }
        val out = ArrayList<Int>()
        var j = n
        while (j > 0) { out += via[j]; j = from[j] }
        // Consecutive unknown characters form one <unk> token.
        val merged = ArrayList<Int>(out.size)
        for (id in out.asReversed()) if (!(id == unkId && merged.lastOrNull() == unkId)) merged += id
        return merged.toIntArray()
    }

    fun decode(tokens: IntArray): String = buildString {
        for (t in tokens) {
            if (t < 0 || t >= pieces.size) continue
            when (types[t]) {
                NORMAL, USER_DEFINED -> append(pieces[t])
                UNKNOWN -> append(" ")
            }
        }
    }.replace(SPACE, ' ').trim().replace(WS, " ")

    companion object {
        const val NORMAL = 1
        const val UNKNOWN = 2
        const val CONTROL = 3
        const val USER_DEFINED = 4
        const val SPACE = '▁'
        private val WS = Regex("""\s+""")

        fun load(f: File) = SentencePiece(f.readLines(Charsets.UTF_8).filter { it.isNotEmpty() })
    }
}
