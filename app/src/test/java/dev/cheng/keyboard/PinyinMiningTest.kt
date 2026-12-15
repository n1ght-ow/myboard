package dev.cheng.keyboard

import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.TouchSample
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Mines the production lexicon for inputs whose first candidate is not the dictionary word that the
 * typed letters spell exactly. Writes a full report to build/reports/pinyin-mining.txt.
 */
class PinyinMiningTest {

    private val fuzzyPairs = setOf(
        "nei" to "na", "na" to "nei",
        "lu" to "lv", "lv" to "lu",
        "nu" to "nv", "nv" to "nu",
        "zhei" to "zhe", "zhe" to "zhei",
    )

    private fun classify(headSyl: String, letters: String, expectedSyl: String): String {
        if (headSyl.isBlank()) return "ENGLISH"
        val headLetters = headSyl.replace(" ", "")
        if (headLetters == letters) return if (headSyl == expectedSyl) "HOMOPHONE" else "FRAGMENTED"
        val gap = headLetters.length - letters.length
        if (gap > 0 && headLetters.startsWith(letters)) return "OPENED"
        if (gap < 0 && letters.startsWith(headLetters)) return "TRUNCATED"
        if (gap == 0) {
            var diff = -1
            for (i in letters.indices) {
                if (letters[i] != headLetters[i]) {
                    if (diff >= 0) return "OTHER"
                    diff = i
                }
            }
            val hp = headSyl.split(' ')
            val ep = expectedSyl.split(' ')
            if (hp.size == ep.size) {
                for (i in hp.indices) {
                    if (hp[i] != ep[i]) {
                        if (fuzzyPairs.contains(hp[i] to ep[i])) return "VARIANT"
                        if (hp[i].length == ep[i].length && hp[i].dropLast(1) == ep[i].dropLast(1)) return "VARIANT_FINAL"
                    }
                }
            }
            return "TYPO_SUB"
        }
        if (gap == 1) return "TYPO_INS"
        if (gap == -1) return "TYPO_DEL"
        if (headLetters.toCharArray().sorted() == letters.toCharArray().sorted()) return "TYPO_SWAP"
        return "OTHER"
    }

    @Test
    fun mineWholeWordSuppressed() {
        val env = LexiconTestEnv.shared
        val lexicon = env.lexicon
        val d = PinyinDecoder(env.syllables).also {
            it.lexicon = lexicon
            it.latin = env.latin
            it.ngram = env.ngram
        }
        val progress = File("build/reports/pinyin-progress.txt")
        progress.parentFile?.mkdirs()

        val best = LinkedHashMap<String, FullEntry>()
        val sorted = lexicon.allEntries
            .filter {
                it.nsy in 2..6 &&
                    it.row.freq >= 300 &&
                    it.row.letters.all { c -> c in 'a'..'z' } &&
                    'v' !in it.row.letters
            }
            .sortedByDescending { it.row.freq }
        for (e in sorted) best.putIfAbsent(e.row.letters, e)
        progress.writeText("distinct letters=${best.size}\n", StandardCharsets.UTF_8)

        var total = 0
        var top1 = 0
        val classes = LinkedHashMap<String, IntArray>()
        val misses = ArrayList<String>()
        val started = System.currentTimeMillis()

        for ((letters, entry) in best) {
            if (System.currentTimeMillis() - started > 20 * 60_000L) break
            total++
            if (total % 20_000 == 0) {
                progress.appendText(
                    "processed=$total misses=${misses.size} elapsed=${(System.currentTimeMillis() - started) / 1000}s\n",
                    StandardCharsets.UTF_8,
                )
            }
            val decoded = d.decode(
                letters,
                fuzzy = false,
                touchHints = List(letters.length) { "" },
                touchSamples = letters.map { TouchSample(primary = it) },
            )
            val cands = decoded.candidates
            val rank = cands.indexOfFirst { it.text == entry.row.text }
            if (rank == 0) { top1++; continue }
            val head = cands.firstOrNull()
            val cls = if (head == null) "EMPTY" else classify(head.syllables, letters, entry.row.syllables)
            val st = classes.getOrPut(cls) { IntArray(4) }
            st[0]++
            if (rank in 1..2) st[1]++ else if (rank in 3..4) st[2]++ else st[3]++
            val top3s = cands.take(3).joinToString(" | ") { "${it.text}[${it.syllables}]@${it.freq}" }
            misses += "$letters\t${entry.row.text}[${entry.row.syllables}]@${entry.row.freq}\trank=${rank + 1}\t$cls\t$top3s"
        }

        val report = File("build/reports/pinyin-mining.txt")
        val sb = StringBuilder()
        sb.appendLine("TOTAL=$total TOP1=$top1 MISSES=${misses.size}")
        classes.forEach { (k, st) -> sb.appendLine("CLASS $k total=${st[0]} rank2-3=${st[1]} rank4-5=${st[2]} absent=${st[3]}") }
        sb.appendLine("--- sample per class ---")
        classes.keys.forEach { k ->
            sb.appendLine("### $k")
            misses.filter { it.contains("\t$k\t") }.take(25).forEach { sb.appendLine(it) }
        }
        report.writeText(sb.toString(), StandardCharsets.UTF_8)
        File("build/reports/pinyin-badcases.tsv").writeText(misses.joinToString("\n"), StandardCharsets.UTF_8)
        progress.appendText("DONE total=$total misses=${misses.size}\n", StandardCharsets.UTF_8)
    }
}
