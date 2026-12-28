package dev.cheng.keyboard

import dev.cheng.keyboard.engine.BinaryLM
import dev.cheng.keyboard.engine.BinaryLexicon
import dev.cheng.keyboard.engine.ChineseNgram
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

data class FullEntry(
    val row: LexRow,
    val initials: String,
    val nsy: Int,
)

/**
 * Test wrapper backed directly by the production memory-mapped [BinaryLexicon] asset.
 * Exposes [allEntries] for mining tests while delegating every [Lexicon] call verbatim.
 */
class BinaryTestLexicon(val binary: BinaryLexicon) : Lexicon by binary {
    val allEntries: List<FullEntry> by lazy {
        val out = ArrayList<FullEntry>(binary.entryCount)
        binary.forEachEntry { row, initials, nsy ->
            out += FullEntry(row, initials, nsy)
        }
        out
    }
}

class LexiconTestEnv(
    val syllables: Set<String>,
    val lexicon: BinaryTestLexicon,
    val latin: LatinDecoder,
    val lm: BinaryLM,
    val ngram: ChineseNgram = ChineseNgram.Empty,
) {
    companion object {
        val shared: LexiconTestEnv by lazy { build() }

        fun resolveAsset(relPath: String): File {
            val direct = File("src/main/assets/$relPath")
            if (direct.exists()) return direct
            val fromRoot = File("app/src/main/assets/$relPath")
            if (fromRoot.exists()) return fromRoot
            error("Asset not found: $relPath (cwd=${File(".").absolutePath})")
        }

        private fun build(): LexiconTestEnv {
            val syllables = resolveAsset("dict/syllables.txt").readLines(StandardCharsets.UTF_8)
                .map { it.replace("\uFEFF", "").trim().lowercase() }
                .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
                .toSet()
            val binary = BinaryLexicon.open(resolveAsset("dict/lexicon.bin"))
            val lexicon = BinaryTestLexicon(binary)
            val latin = LatinDecoder()
            GZIPInputStream(resolveAsset("dict/english.tsv.gz").inputStream()).bufferedReader(StandardCharsets.UTF_8).use { reader ->
                latin.load(
                    reader.lineSequence().mapNotNull { line ->
                        val tab = line.indexOf('\t')
                        if (tab <= 0) return@mapNotNull null
                        val freq = line.substring(tab + 1).trim().toIntOrNull() ?: return@mapNotNull null
                        line.substring(0, tab) to freq
                    },
                )
            }
            val lm = BinaryLM.open(resolveAsset("dict/lm.bin"))
            return LexiconTestEnv(syllables, lexicon, latin, lm)
        }
    }
}
