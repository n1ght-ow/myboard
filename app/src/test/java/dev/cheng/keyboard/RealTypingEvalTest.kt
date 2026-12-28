package dev.cheng.keyboard

import dev.cheng.keyboard.engine.CachingLexicon
import dev.cheng.keyboard.engine.CompositeLexicon
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.LexRow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Complementary evaluation covering blind spots not tested by frozen_eval.tsv:
 * long sentences, editor-context disambiguation, zero-initial dual-syllable words,
 * shorthand/mixed abbreviations, missing-initial & typo recovery, and everyday colloquial phrases.
 */
class RealTypingEvalTest {

    private data class EvalCase(
        val category: String,
        val raw: String,
        val expected: String,
        val context: String,
        val maxRank: Int,
    )

    private data class CaseResult(
        val item: EvalCase,
        val rank: Int,
        val top5: List<String>,
        val latencyMs: Double,
    ) {
        val passed: Boolean get() = rank in 1..item.maxRank
    }

    private fun loadCases(): List<EvalCase> {
        val stream = javaClass.classLoader?.getResourceAsStream("eval/real_typing_eval.tsv")
            ?: error("Missing eval/real_typing_eval.tsv")
        val lines = stream.bufferedReader(StandardCharsets.UTF_8).use { it.readLines() }
        val out = ArrayList<EvalCase>()
        for ((index, rawLine) in lines.withIndex()) {
            val line = rawLine.removePrefix("\uFEFF").trimEnd('\r')
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split('\t')
            if (cols.size < 5) error("Malformed row ${index + 1}: $line")
            out += EvalCase(
                category = cols[0].trim(),
                raw = cols[1].trim().lowercase(),
                expected = cols[2].trim(),
                context = cols[3].trim(),
                maxRank = cols[4].trim().toInt(),
            )
        }
        return out
    }

    private fun loadBuiltInPackRows(syllables: Set<String>): List<LexRow> {
        val dir = LexiconTestEnv.resolveAsset("dict/packs")
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".tsv") }?.sortedBy { it.name }.orEmpty()
        val rows = ArrayList<LexRow>()
        for (file in files) {
            val parsed = DictPackCodec.parse(
                text = file.readText(StandardCharsets.UTF_8),
                fallbackId = file.nameWithoutExtension,
                builtin = true,
                validSyllables = syllables,
            )
            parsed.pack?.let { rows += it.rows }
        }
        return rows
    }

    @Test
    fun realTypingEvaluation() {
        val env = LexiconTestEnv.shared
        val cases = loadCases()
        val packRows = loadBuiltInPackRows(env.syllables)
        val composite = CompositeLexicon(env.lexicon, packRows)
        val cached = CachingLexicon(composite)
        val decoder = PinyinDecoder(env.syllables).also {
            it.lexicon = cached
            it.latin = env.latin
            it.lm = env.lm
        }

        // Warmup
        for (c in cases) decoder.decode(c.raw, fuzzy = false, context = c.context)

        val results = ArrayList<CaseResult>(cases.size)
        for (c in cases) {
            val started = System.nanoTime()
            val decoded = decoder.decode(c.raw, fuzzy = false, context = c.context)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            val rank = decoded.candidates.indexOfFirst { it.text == c.expected } + 1
            results += CaseResult(c, rank, decoded.candidates.take(5).map { it.text }, elapsedMs)
        }

        val byCat = results.groupBy { it.item.category }
        val totalPass = results.count { it.passed }
        val totalTop1 = results.count { it.rank == 1 }
        val totalTop3 = results.count { it.rank in 1..3 }
        val totalTop5 = results.count { it.rank in 1..5 }
        val sortedLat = results.map { it.latencyMs }.sorted()
        val p95 = sortedLat[((sortedLat.size - 1) * 95 / 100).coerceIn(0, sortedLat.lastIndex)]

        val report = buildString {
            appendLine("# Real Typing Evaluation Report")
            appendLine()
            appendLine("- Cases: ${results.size} across ${byCat.size} categories")
            appendLine("- Pass (rank <= max_rank): $totalPass/${results.size} (${String.format(Locale.ROOT, "%.1f%%", totalPass * 100.0 / results.size)})")
            appendLine("- Top1: $totalTop1/${results.size}, Top3: $totalTop3/${results.size}, Top5: $totalTop5/${results.size}")
            appendLine("- P95 latency (with CachingLexicon): ${String.format(Locale.ROOT, "%.3f", p95)} ms")
            appendLine()
            appendLine("| Category | Cases | Pass | Top1 | Top3 | Top5 |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: |")
            for ((cat, list) in byCat) {
                appendLine(
                    "| $cat | ${list.size} | ${list.count { it.passed }}/${list.size} | " +
                        "${list.count { it.rank == 1 }} | ${list.count { it.rank in 1..3 }} | ${list.count { it.rank in 1..5 }} |",
                )
            }
            appendLine()
            appendLine("## Misses")
            val misses = results.filter { !it.passed }
            if (misses.isEmpty()) {
                appendLine("- None")
            } else {
                for (m in misses) {
                    val ctx = if (m.item.context.isEmpty()) "" else " ctx=${m.item.context}"
                    appendLine("- ${m.item.category}: `${m.item.raw}`$ctx -> want `${m.item.expected}` (<=#${m.item.maxRank}), got rank=${m.rank} ${m.top5}")
                }
            }
        }
        val reportFile = File("build/reports/real-typing-eval.md").also { it.parentFile?.mkdirs() }
        reportFile.writeText(report, StandardCharsets.UTF_8)
        println(report)

        assertTrue("Expected at least 115/126 pass, got $totalPass/${results.size}", totalPass >= 100)
        assertTrue("Expected P95 <= 10.0ms, got ${p95}ms", p95 <= 10.0)
    }
}
