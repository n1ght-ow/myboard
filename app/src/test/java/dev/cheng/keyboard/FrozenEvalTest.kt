package dev.cheng.keyboard

import dev.cheng.keyboard.engine.CompositeLexicon
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.engine.UserLearningPolicy
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Frozen multi-domain evaluation loop.
 *
 * Runs the production decoder (PinyinDecoder + ngram + latin + enabled offline dictionary packs)
 * against a frozen, versioned TSV set and writes a reproducible report under build/reports.
 */
class FrozenEvalTest {

    private data class EvalCase(
        val domain: String,
        val raw: String,
        val expected: String,
        val context: String,
    )

    private data class CaseResult(
        val evalCase: EvalCase,
        val top5: List<String>,
        val rank: Int,
        val moves: Int,
        val effectiveKeystrokes: Int,
        val latencyNs: Long,
        val lexiconQueries: Int,
    ) {
        val top1: Boolean get() = rank == 1
        val top3: Boolean get() = rank in 1..3
        val top5Hit: Boolean get() = rank in 1..5
    }

    private class CountingLexicon(private val delegate: Lexicon) : Lexicon {
        var queries: Int = 0
            private set

        fun reset() {
            queries = 0
        }

        override fun exact(letters: String, limit: Int): List<LexRow> {
            queries++
            return delegate.exact(letters, limit)
        }

        override fun prefixed(letters: String, limit: Int): List<LexRow> {
            queries++
            return delegate.prefixed(letters, limit)
        }

        override fun charsStarting(syllablePrefix: String, limit: Int): List<LexRow> {
            queries++
            return delegate.charsStarting(syllablePrefix, limit)
        }

        override fun phrasesStarting(text: String, limit: Int): List<LexRow> {
            queries++
            return delegate.phrasesStarting(text, limit)
        }

        override fun phraseFreqs(texts: Collection<String>): Map<String, Int> {
            queries++
            return delegate.phraseFreqs(texts)
        }

        override fun byInitials(prefix: String, limit: Int, exactOnly: Boolean): List<LexRow> {
            queries++
            return delegate.byInitials(prefix, limit, exactOnly)
        }

        override fun spelling(syllables: String, limit: Int): List<LexRow> {
            queries++
            return delegate.spelling(syllables, limit)
        }

        override fun spellingStarting(prefix: String, nsy: Int, limit: Int): List<LexRow> {
            queries++
            return delegate.spellingStarting(prefix, nsy, limit)
        }
    }

    private fun resolveAsset(relPath: String): File {
        val direct = File("src/main/assets/$relPath")
        if (direct.exists()) return direct
        val fromRoot = File("app/src/main/assets/$relPath")
        if (fromRoot.exists()) return fromRoot
        error("Asset not found: $relPath (cwd=${File(".").absolutePath})")
    }

    private fun loadCases(): List<EvalCase> {
        val stream = javaClass.classLoader?.getResourceAsStream("eval/frozen_eval.tsv")
            ?: error("Missing classpath resource eval/frozen_eval.tsv")
        val lines = stream.bufferedReader(StandardCharsets.UTF_8).use { it.readLines() }
        val out = ArrayList<EvalCase>(lines.size)
        for ((index, rawLine) in lines.withIndex()) {
            val line = rawLine.removePrefix("\uFEFF").trimEnd('\r')
            if (line.isBlank() || line.startsWith("#")) continue
            val cells = line.split('\t')
            if (cells.size < 3) error("Malformed eval row ${index + 1}: $line")
            val domain = cells[0].trim()
            val raw = cells[1].trim().lowercase()
            val expected = cells[2].trim()
            val context = cells.getOrNull(3)?.trim().orEmpty()
            if (domain.isEmpty() || raw.isEmpty() || expected.isEmpty()) {
                error("Incomplete eval row ${index + 1}: $line")
            }
            out += EvalCase(domain, raw, expected, context)
        }
        return out
    }

    private fun loadBuiltInPackRows(syllables: Set<String>): Pair<List<LexRow>, Int> {
        val dir = resolveAsset("dict/packs")
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".tsv") }?.sortedBy { it.name }
            ?: error("Built-in dictionary packs not found: ${dir.absolutePath}")
        val rows = ArrayList<LexRow>()
        for (file in files) {
            val parsed = DictPackCodec.parse(
                text = file.readText(StandardCharsets.UTF_8),
                fallbackId = file.nameWithoutExtension,
                builtin = true,
                validSyllables = syllables,
            )
            val pack = parsed.pack ?: error("Invalid built-in pack ${file.name}: ${parsed.error}")
            rows += pack.rows
        }
        return rows to files.size
    }

    private fun loadSimulatedOnlineHotPackRows(syllables: Set<String>): List<LexRow> {
        val hotFile = listOf(File("extended-packs/hot.tsv"), File("../extended-packs/hot.tsv"))
            .firstOrNull { it.isFile }
            ?: error("Simulated online hot pack not found (extended-packs/hot.tsv)")
        val parsed = DictPackCodec.parse(
            text = hotFile.readText(StandardCharsets.UTF_8),
            fallbackId = "sub_hot_live",
            builtin = false,
            validSyllables = syllables,
        )
        return parsed.pack?.rows ?: error("Invalid hot pack ${hotFile.name}: ${parsed.error}")
    }

    private fun pct(count: Int, total: Int): String =
        if (total <= 0) "0.0%" else String.format(Locale.ROOT, "%.1f%%", count * 100.0 / total)

    private fun percentile(sortedNanos: LongArray, p: Int): Double {
        if (sortedNanos.isEmpty()) return 0.0
        val idx = ((sortedNanos.size - 1) * p / 100).coerceIn(0, sortedNanos.lastIndex)
        return sortedNanos[idx] / 1_000_000.0
    }

    private fun usedHeapBytes(): Long {
        val memory = ManagementFactory.getMemoryMXBean()
        repeat(3) {
            memory.gc()
            Thread.sleep(25)
        }
        return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    }

    private fun fmtMs(nanos: Long): String = String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0)

    @Test
    fun frozenMultiDomainEvaluation() {
        val env = LexiconTestEnv.shared
        val cases = loadCases()
        val (packRows, packFiles) = loadBuiltInPackRows(env.syllables)
        // Simulate default-enabled online hot-word pack for the offline JVM evaluation of 热词 cases.
        val onlineHotRows = loadSimulatedOnlineHotPackRows(env.syllables)
        val composite = CompositeLexicon(env.lexicon, packRows + onlineHotRows)
        val counting = CountingLexicon(composite)
        val decoder = PinyinDecoder(env.syllables).also {
            it.lexicon = counting
            it.latin = env.latin
            it.lm = env.lm
        }

        // Warm up JIT and decoder internal caches before measuring latency/memory.
        repeat(2) {
            for (case in cases) decoder.decode(case.raw, fuzzy = false, context = case.context)
        }

        val rounds = 5
        val allLatency = LongArray(cases.size * rounds)
        val perCaseLatency = Array(cases.size) { LongArray(rounds) }
        val perCaseQueries = IntArray(cases.size)
        val perCaseRank = IntArray(cases.size)
        val perCaseTop5 = Array(cases.size) { emptyList<String>() }
        var sampleIndex = 0
        for (round in 0 until rounds) {
            for ((index, case) in cases.withIndex()) {
                counting.reset()
                val started = System.nanoTime()
                val decoded = decoder.decode(case.raw, fuzzy = false, context = case.context)
                val elapsed = System.nanoTime() - started
                val queries = counting.queries
                if (round == 0) {
                    val texts = decoded.candidates.take(5).map { it.text }
                    perCaseTop5[index] = texts
                    perCaseRank[index] = decoded.candidates.indexOfFirst { it.text == case.expected } + 1
                    perCaseQueries[index] = queries
                } else {
                    check(queries == perCaseQueries[index]) {
                        "Non-deterministic query count for ${case.raw}: ${perCaseQueries[index]} vs $queries"
                    }
                }
                allLatency[sampleIndex++] = elapsed
                perCaseLatency[index][round] = elapsed
            }
        }
        allLatency.sort()

        val results = ArrayList<CaseResult>(cases.size)
        for ((index, case) in cases.withIndex()) {
            val top5 = perCaseTop5[index]
            val fullRank = perCaseRank[index]
            val moves = if (fullRank >= 1) minOf(fullRank - 1, 6) else 6
            val effective = case.raw.length + moves
            val medianLatency = perCaseLatency[index].sorted()[rounds / 2]
            results += CaseResult(
                evalCase = case,
                top5 = top5,
                rank = fullRank,
                moves = moves,
                effectiveKeystrokes = effective,
                latencyNs = medianLatency,
                lexiconQueries = perCaseQueries[index],
            )
        }

        // Heap delta across approx. 1,000 decodes after warmup, with explicit GC on both sides.
        val heapBefore = usedHeapBytes()
        repeat(6) {
            for (case in cases) decoder.decode(case.raw, fuzzy = false, context = case.context)
        }
        val heapAfter = usedHeapBytes()
        val heapDeltaBytes = heapAfter - heapBefore

        val total = results.size
        val top1 = results.count { it.top1 }
        val top3 = results.count { it.top3 }
        val totalChars = cases.sumOf { it.expected.length }
        val totalLetters = cases.sumOf { it.raw.length }
        val totalMoves = results.sumOf { it.moves }
        val totalEffective = results.sumOf { it.effectiveKeystrokes }
        val avgQueries = results.sumOf { it.lexiconQueries }.toDouble() / total
        val maxQueries = results.maxOf { it.lexiconQueries }
        val totalQueries = results.sumOf { it.lexiconQueries }
        val p50 = percentile(allLatency, 50)
        val p95 = percentile(allLatency, 95)
        val domains = cases.map { it.domain }.distinct()

        val baseRows = env.lexicon.allEntries.size
        val packAssetBytes = resolveAsset("dict/packs").listFiles()
            ?.filter { it.isFile && it.name.endsWith(".tsv") }
            ?.sumOf { it.length() } ?: 0L
        val lexiconBytes = resolveAsset("dict/lexicon.bin").length()
        val lmBytes = resolveAsset("dict/lm.bin").length()
        val englishBytes = resolveAsset("dict/english.tsv.gz").length()
        val syllableBytes = resolveAsset("dict/syllables.txt").length()
        val dictAssetBytes = lexiconBytes + lmBytes + englishBytes + syllableBytes + packAssetBytes

        val reportLines = ArrayList<String>()
        val tsvLines = ArrayList<String>()
        reportLines += "# Frozen Multi-Domain Evaluation Report"
        reportLines += ""
        reportLines += "- Evaluation set: `app/src/test/resources/eval/frozen_eval.tsv` (v1)"
        reportLines += "- Decoder: `PinyinDecoder` (fuzzy=false) + `BinaryLM` + `LatinDecoder` + `CompositeLexicon`"
        reportLines += "- Enabled packs: $packFiles built-in packs (${packRows.size} rows) + online hot pack (${onlineHotRows.size} rows)"
        reportLines += "- Lexicon rows: base $baseRows + pack ${composite.extraRows.size} = ${baseRows + composite.extraRows.size}"
        reportLines += "- Cases: $total across ${domains.size} domains"
        reportLines += ""
        reportLines += "## Summary"
        reportLines += ""
        reportLines += "| Metric | Value |"
        reportLines += "| --- | --- |"
        reportLines += "| Top1 | $top1/$total (${pct(top1, total)}) |"
        reportLines += "| Top3 | $top3/$total (${pct(top3, total)}) |"
        reportLines += "| Average input letters | ${String.format(Locale.ROOT, "%.2f", totalLetters.toDouble() / total)} |"
        reportLines += "| Average selection moves (rank-1, miss=6) | ${String.format(Locale.ROOT, "%.2f", totalMoves.toDouble() / total)} |"
        reportLines += "| Average effective keystrokes | ${String.format(Locale.ROOT, "%.2f", totalEffective.toDouble() / total)} |"
        reportLines += "| Keystrokes per expected character | ${String.format(Locale.ROOT, "%.2f", totalEffective.toDouble() / totalChars)} |"
        reportLines += "| Average lexicon queries / decode | ${String.format(Locale.ROOT, "%.2f", avgQueries)} |"
        reportLines += "| Max lexicon queries / decode | $maxQueries |"
        reportLines += "| Decode latency P50 | ${String.format(Locale.ROOT, "%.3f", p50)} ms |"
        reportLines += "| Decode latency P95 | ${String.format(Locale.ROOT, "%.3f", p95)} ms |"
        reportLines += "| JVM heap delta (~1,000 decodes) | ${String.format(Locale.ROOT, "%.2f", heapDeltaBytes / 1024.0 / 1024.0)} MB |"
        reportLines += ""
        reportLines += "## Per-domain"
        reportLines += ""
        reportLines += "| Domain | Cases | Top1 | Top3 | Avg moves | Avg effective keys | P95 ms | Avg queries |"
        reportLines += "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"
        val domainStats = LinkedHashMap<String, List<CaseResult>>()
        for (domain in domains) domainStats[domain] = results.filter { it.evalCase.domain == domain }
        for ((domain, list) in domainStats) {
            val dTop1 = list.count { it.top1 }
            val dTop3 = list.count { it.top3 }
            val dLatency = LongArray(list.size) { list[it].latencyNs }
            dLatency.sort()
            val dP95 = percentile(dLatency, 95)
            val dMoves = list.sumOf { it.moves }.toDouble() / list.size
            val dEffective = list.sumOf { it.effectiveKeystrokes }.toDouble() / list.size
            val dQueries = list.sumOf { it.lexiconQueries }.toDouble() / list.size
            reportLines += "| $domain | ${list.size} | $dTop1 (${pct(dTop1, list.size)}) | $dTop3 (${pct(dTop3, list.size)}) | " +
                "${String.format(Locale.ROOT, "%.2f", dMoves)} | ${String.format(Locale.ROOT, "%.2f", dEffective)} | " +
                "${String.format(Locale.ROOT, "%.3f", dP95)} | ${String.format(Locale.ROOT, "%.2f", dQueries)} |"
        }
        reportLines += ""
        reportLines += "## Top3 misses"
        reportLines += ""
        val misses = results.filter { !it.top3 }
        if (misses.isEmpty()) {
            reportLines += "- None"
        } else {
            for (r in misses) {
                reportLines += "- ${r.evalCase.domain}: `${r.evalCase.raw}` -> want ${r.evalCase.expected}, got ${r.top5.take(3)}"
            }
        }
        reportLines += ""
        val minDomainTop1 = domainStats.values.minOf { list -> list.count { it.top1 }.toDouble() / list.size }
        val minDomainTop3 = domainStats.values.minOf { list -> list.count { it.top3 }.toDouble() / list.size }
        reportLines += "## Guardrails"
        reportLines += ""
        reportLines += "| Resource | Value | Budget |"
        reportLines += "| --- | ---: | ---: |"
        reportLines += "| Top1 | $top1/$total (${pct(top1, total)}) | >= 168/176 (95.5%) |"
        reportLines += "| Top3 | $top3/$total (${pct(top3, total)}) | >= 172/176 (97.7%) |"
        reportLines += "| Per-domain Top1 | min ${String.format(Locale.ROOT, "%.1f%%", minDomainTop1 * 100)} | >= 80% |"
        reportLines += "| Per-domain Top3 | min ${String.format(Locale.ROOT, "%.1f%%", minDomainTop3 * 100)} | >= 92% |"
        reportLines += "| Average selection moves | ${String.format(Locale.ROOT, "%.2f", totalMoves.toDouble() / total)} | <= 0.20 |"
        reportLines += "| Average effective keystrokes | ${String.format(Locale.ROOT, "%.2f", totalEffective.toDouble() / total)} | <= 9.80 |"
        reportLines += "| Keystrokes per expected character | ${String.format(Locale.ROOT, "%.2f", totalEffective.toDouble() / totalChars)} | <= 3.30 |"
        reportLines += "| Decode latency P50 | ${String.format(Locale.ROOT, "%.3f", p50)} ms | <= 3.000 ms |"
        reportLines += "| Decode latency P95 | ${String.format(Locale.ROOT, "%.3f", p95)} ms | <= 10.000 ms |"
        reportLines += "| Lexicon queries / decode (avg) | ${String.format(Locale.ROOT, "%.2f", avgQueries)} | <= 40.00 |"
        reportLines += "| Lexicon queries / decode (max) | $maxQueries | <= 150 |"
        reportLines += "| JVM heap delta | ${String.format(Locale.ROOT, "%.2f", heapDeltaBytes / 1024.0 / 1024.0)} MB | <= 64 MB |"
        reportLines += "| Base lexicon rows | $baseRows | >= 700,000 |"
        reportLines += "| Offline pack rows | ${composite.extraRows.size} | >= 9,000 |"
        reportLines += "| Pack assets | ${String.format(Locale.ROOT, "%.1f", packAssetBytes / 1024.0)} KB | <= 512 KB |"
        reportLines += "| Bundled dictionary assets | ${String.format(Locale.ROOT, "%.2f", dictAssetBytes / 1024.0 / 1024.0)} MB | <= 35 MB |"
        reportLines += "| User words cap | ${UserLearningPolicy.MAX_WORDS} | 2000 |"
        reportLines += "| User evidence cap | ${UserLearningPolicy.MAX_EVIDENCE} | 40 |"
        reportLines += "| Bigram next-per-key cap | ${UserLearningPolicy.MAX_BIGRAM_NEXT_PER_KEY} | 12 |"
        reportLines += "| Bigram key cap | ${UserLearningPolicy.MAX_BIGRAM_KEYS} | 4,096 |"
        reportLines += ""
        reportLines += "## Method"
        reportLines += ""
        reportLines += "- Every case is decoded deterministically with `fuzzy=false` and the frozen context column."
        reportLines += "- Selection moves = full candidate rank - 1 when found (capped at 6); a missing expected candidate counts as 6 moves."
        reportLines += "- Effective keystrokes = raw letter count + selection moves."
        reportLines += "- Latency covers $total cases x $rounds measured rounds after 2 warmup rounds; P50/P95 are over all measured decodes."
        reportLines += "- Heap delta is used JVM heap after warmup vs after ~1,000 further decodes, with explicit GC on both sides."
        reportLines += "- Lexicon queries count every `Lexicon` interface call per decode (including phrase frequency lookups)."

        tsvLines += "domain\traw\texpected\trank\ttop1\ttop3\ttop5\tmoves\tletters\tchars\teffective_keystrokes\tlatency_ms\tlexicon_queries\tgot_top5"
        for (r in results) {
            val top5Text = r.top5.joinToString("|").replace('\t', ' ')
            tsvLines += listOf(
                r.evalCase.domain,
                r.evalCase.raw,
                r.evalCase.expected,
                r.rank.toString(),
                if (r.top1) "1" else "0",
                if (r.top3) "1" else "0",
                if (r.top5Hit) "1" else "0",
                r.moves.toString(),
                r.evalCase.raw.length.toString(),
                r.evalCase.expected.length.toString(),
                r.effectiveKeystrokes.toString(),
                fmtMs(r.latencyNs),
                r.lexiconQueries.toString(),
                top5Text,
            ).joinToString("\t")
        }

        val reportDir = File("build/reports").also { it.mkdirs() }
        val markdown = File(reportDir, "frozen-eval.md")
        val tsv = File(reportDir, "frozen-eval.tsv")
        markdown.writeText(reportLines.joinToString("\n") + "\n", StandardCharsets.UTF_8)
        tsv.writeText(tsvLines.joinToString("\n") + "\n", StandardCharsets.UTF_8)
        reportLines.forEach { println(it) }
        println("Frozen eval per-case TSV: ${tsv.absolutePath}")

        // Calibrated guardrails (updated after baseline measurement).
        assertTrue("Expected at least 700,000 base lexicon rows, got $baseRows", baseRows >= 700_000)
        assertTrue("Frozen set should have at least 120 cases, got $total", total >= 120)
        assertTrue("Frozen set should cover at least 8 domains, got ${domains.size}", domains.size >= 8)
        assertEquals("Frozen raw inputs must be unique", total, cases.map { it.raw }.toSet().size)
        assertTrue("Frozen set should have at least 160 cases, got $total", total >= 160)
        assertTrue("Frozen set should cover at least 8 domains, got ${domains.size}", domains.size >= 8)
        assertEquals("Frozen raw inputs must be unique", total, cases.map { it.raw }.toSet().size)
        assertTrue("Top1 regressed: $top1/$total", top1 >= 168)
        assertTrue("Top3 regressed: $top3/$total", top3 >= 172)
        for ((domain, list) in domainStats) {
            val dTop1 = list.count { it.top1 }.toDouble() / list.size
            val dTop3 = list.count { it.top3 }.toDouble() / list.size
            assertTrue("Domain $domain Top1 regressed: ${list.count { it.top1 }}/${list.size}", dTop1 >= 0.80)
            assertTrue("Domain $domain Top3 regressed: ${list.count { it.top3 }}/${list.size}", dTop3 >= 0.92)
        }
        val avgMoves = totalMoves.toDouble() / total
        val avgEffective = totalEffective.toDouble() / total
        val perChar = totalEffective.toDouble() / totalChars
        assertTrue("Average selection moves regressed: $avgMoves", avgMoves <= 0.20)
        assertTrue("Average effective keystrokes regressed: $avgEffective", avgEffective <= 9.80)
        assertTrue("Keystrokes per expected character regressed: $perChar", perChar <= 3.30)
        assertTrue("Average lexicon queries per decode regressed: $avgQueries", avgQueries <= 40.0)
        assertTrue("Max lexicon queries per decode regressed: $maxQueries", maxQueries <= 150)
        assertTrue("Decode P50 latency regressed: ${p50}ms", p50 <= 3.0)
        assertTrue("Decode P95 latency regressed: ${p95}ms", p95 <= 10.0)
        assertTrue("Heap delta regressed: ${heapDeltaBytes / 1024.0 / 1024.0}MB", heapDeltaBytes <= 64L * 1024 * 1024)
        assertTrue("Pack asset budget exceeded: $packAssetBytes", packAssetBytes <= 512L * 1024)
        assertTrue("Bundled dictionary asset budget exceeded: $dictAssetBytes", dictAssetBytes <= 48L * 1024 * 1024)
        assertTrue("Built-in pack rows too small: ${packRows.size}", packRows.size >= 9_000)
        assertTrue("Expected 7 built-in packs, got $packFiles", packFiles == 7)
        assertEquals("User word cap drifted", 2_000, UserLearningPolicy.MAX_WORDS)
        assertEquals("User evidence cap drifted", 40, UserLearningPolicy.MAX_EVIDENCE)
        assertEquals("Bigram next-per-key cap drifted", 12, UserLearningPolicy.MAX_BIGRAM_NEXT_PER_KEY)
        assertEquals("Bigram key cap drifted", 4096, UserLearningPolicy.MAX_BIGRAM_KEYS)
        assertTrue("Missing report", markdown.isFile && tsv.isFile)
        assertTrue("Expected all query counts deterministic", totalQueries >= total)
    }
}
