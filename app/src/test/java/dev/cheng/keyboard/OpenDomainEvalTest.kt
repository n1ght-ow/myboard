package dev.cheng.keyboard

import dev.cheng.keyboard.engine.CachingLexicon
import dev.cheng.keyboard.engine.CompositeLexicon
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.GramLM
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.LexRow
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Open-domain evaluation deliberately avoiding ChineseLM.NEXT_HINTS and COLLOQUIAL_PHRASES
 * so real statistical LM capacity (MBLM v2 and optional external Wanxiang .gram) is measured.
 */
class OpenDomainEvalTest {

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
        val top1: String,
        val top5: List<String>,
        val cer: Double,
        val latencyMs: Double,
    ) {
        val passed: Boolean get() = rank in 1..item.maxRank
    }

    private fun loadCases(): List<EvalCase> {
        val stream = javaClass.classLoader?.getResourceAsStream("eval/open_domain_eval.tsv")
            ?: error("Missing eval/open_domain_eval.tsv")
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

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    private fun runPass(decoder: PinyinDecoder, cases: List<EvalCase>): List<CaseResult> {
        for (c in cases) decoder.decode(c.raw, fuzzy = false, context = c.context)
        val results = ArrayList<CaseResult>(cases.size)
        for (c in cases) {
            val started = System.nanoTime()
            val decoded = decoder.decode(c.raw, fuzzy = false, context = c.context)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            val rank = decoded.candidates.indexOfFirst { it.text == c.expected } + 1
            val top1 = decoded.candidates.firstOrNull()?.text.orEmpty()
            val cer = levenshtein(top1, c.expected).toDouble() / c.expected.length.coerceAtLeast(1)
            results += CaseResult(c, rank, top1, decoded.candidates.take(5).map { it.text }, cer, elapsedMs)
        }
        return results
    }

    private fun summarize(title: String, results: List<CaseResult>): String {
        val byCat = results.groupBy { it.item.category }
        val totalPass = results.count { it.passed }
        val totalTop1 = results.count { it.rank == 1 }
        val totalTop3 = results.count { it.rank in 1..3 }
        val totalTop5 = results.count { it.rank in 1..5 }
        val avgCer = results.map { it.cer }.average() * 100.0
        val sortedLat = results.map { it.latencyMs }.sorted()
        val p50 = sortedLat[((sortedLat.size - 1) * 50 / 100).coerceIn(0, sortedLat.lastIndex)]
        val p95 = sortedLat[((sortedLat.size - 1) * 95 / 100).coerceIn(0, sortedLat.lastIndex)]
        return buildString {
            appendLine("## $title")
            appendLine()
            appendLine("- Cases: ${results.size} across ${byCat.size} categories")
            appendLine("- Pass (rank <= max_rank): $totalPass/${results.size} (${String.format(Locale.ROOT, "%.1f%%", totalPass * 100.0 / results.size)})")
            appendLine("- Top1: $totalTop1/${results.size} (${String.format(Locale.ROOT, "%.1f%%", totalTop1 * 100.0 / results.size)}), Top3: $totalTop3/${results.size}, Top5: $totalTop5/${results.size}")
            appendLine("- Avg Top1 CER: ${String.format(Locale.ROOT, "%.2f%%", avgCer)}")
            appendLine("- Latency P50: ${String.format(Locale.ROOT, "%.3f", p50)} ms, P95: ${String.format(Locale.ROOT, "%.3f", p95)} ms")
            appendLine()
            appendLine("| Category | Cases | Pass | Top1 | Top3 | Top5 | CER |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
            for ((cat, list) in byCat) {
                val catCer = list.map { it.cer }.average() * 100.0
                appendLine(
                    "| $cat | ${list.size} | ${list.count { it.passed }}/${list.size} | " +
                        "${list.count { it.rank == 1 }} | ${list.count { it.rank in 1..3 }} | " +
                        "${list.count { it.rank in 1..5 }} | ${String.format(Locale.ROOT, "%.2f%%", catCer)} |",
                )
            }
            appendLine()
            appendLine("### Misses")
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
    }

    @Test
    fun openDomainEvaluation() {
        val env = LexiconTestEnv.shared
        val cases = loadCases()
        val packRows = loadBuiltInPackRows(env.syllables)
        val cached = CachingLexicon(CompositeLexicon(env.lexicon, packRows))
        val decoder = PinyinDecoder(env.syllables).also {
            it.lexicon = cached
            it.latin = env.latin
            it.lm = env.lm
        }

        val baselineResults = runPass(decoder, cases)
        val report = StringBuilder()
        report.appendLine("# Open-Domain Typing Evaluation Report")
        report.appendLine()
        report.appendLine(summarize("Built-in BinaryLM (v${env.lm.formatVersion}, V=${env.lm.vocabCount}, B=${env.lm.bigramCount}, T=${env.lm.trigramCount})", baselineResults))

        val gramFile = listOf(
            File("tools/cache/wanxiang-lts-zh-hans.gram"),
            File("../tools/cache/wanxiang-lts-zh-hans.gram"),
        ).firstOrNull { it.isFile && it.length() > 0L }
        if (gramFile != null) {
            GramLM.open(gramFile).use { gram ->
                decoder.gramLm = gram
                val gramResults = runPass(decoder, cases)
                val stats = gram.cacheStats()
                report.appendLine()
                report.appendLine(summarize("With External Wanxiang GramLM (${gramFile.name})", gramResults))
                report.appendLine()
                report.appendLine("- GramLM cache stats: pinnedPages=${stats.pinnedPages}, cachedPages=${stats.cachedPages}/${stats.maxCachePages}, hits=${stats.hits}, misses=${stats.misses}, estRAM=${String.format(Locale.ROOT, "%.2f", stats.estimatedRamBytes / (1024.0 * 1024.0))} MB")
                decoder.gramLm = GramLM.Empty
            }
        }

        val reportFile = File("build/reports/open-domain-eval.md").also { it.parentFile?.mkdirs() }
        reportFile.writeText(report.toString(), StandardCharsets.UTF_8)
        println(report.toString())

        val top1 = baselineResults.count { it.rank == 1 }
        val pass = baselineResults.count { it.passed }
        assertTrue("Open-domain pass rate too low: $pass/${baselineResults.size}", pass >= cases.size * 60 / 100)
        assertTrue("Open-domain Top1 too low: $top1/${baselineResults.size}", top1 >= cases.size * 50 / 100)
    }
}
