package dev.cheng.keyboard

import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.TouchSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class PinyinBadCaseMiningTest {

    private fun decoder(): PinyinDecoder {
        val env = LexiconTestEnv.shared
        return PinyinDecoder(env.syllables).also {
            it.lexicon = env.lexicon
            it.latin = env.latin
            it.lm = env.lm
        }
    }

    private fun decodeTop(raw: String, n: Int = 5): List<String> =
        decoder().decode(
            raw,
            fuzzy = false,
            touchHints = List(raw.length) { "" },
            touchSamples = raw.map { TouchSample(primary = it) },
        ).candidates.take(n).map { it.text }

    @Test
    fun exactWholeWordMustStayFirst() {
        val cases = listOf(
            "ganjue" to "感觉",
            "neishi" to "内饰",
            "neili" to "内力",
            "neige" to "内阁",
            "neijiu" to "内疚",
            "daonei" to "岛内",
            "congnei" to "从内",
            "neiye" to "内页",
            "woxian" to "我先",
            "woxia" to "我下",
            "woxi" to "我系",
            "eyu" to "鳄鱼",
            "emo" to "恶魔",
            "edu" to "额度",
            "change" to "嫦娥",
            "age" to "阿哥",
            "ali" to "阿里",
            "aman" to "阿曼",
        )
        val broken = ArrayList<String>()
        for ((raw, want) in cases) {
            val top = decodeTop(raw)
            if (top.firstOrNull() != want) broken += "$raw -> want $want, got $top"
        }
        assertTrue("exact whole words must stay first: ${broken.joinToString("; ")}", broken.isEmpty())
    }

    @Test
    fun fragmentedCompositionNeverOutranksDictionaryWord() {
        val d = decoder()
        val probes = listOf(
            "ganjue" to listOf("感巨额", "感巨鳄", "干巨额", "干巨鳄"),
            "shipinyouxiangongsi" to listOf("视频有限公司"),
            "fangdichankaifashang" to listOf("房地产开发上", "房地产开发伤"),
            "zhongguohulianwangluo" to listOf("中国互联网落", "中国互联网罗"),
            "yanjiuzhongxinzhuren" to listOf("研究中心主人"),
            "shengrendachangweihui" to listOf("生人大常委会", "声人大常委会"),
            "renshizhidugaige" to listOf("认识制度改革", "人士制度改革", "人是制度改革"),
            "lishiwenhuamingcheng" to listOf("历史文化名称"),
            "jiechulaodonghetong" to listOf("接触劳动合同"),
            "fangdichangujiashi" to listOf("房地产估价是", "房地产估价时"),
            "shichangjingjizhixu" to listOf("市场经济只需"),
        )
        val broken = ArrayList<String>()
        for ((raw, junk) in probes) {
            val top = d.decode(raw, fuzzy = false).candidates.take(5).map { it.text }
            val hit = junk.firstOrNull { it == top.firstOrNull() }
            if (hit != null) broken += "$raw -> junk $hit first, got $top"
        }
        assertTrue("fragmented compositions must not be first: ${broken.joinToString("; ")}", broken.isEmpty())
    }

    @Test
    fun samePinyinCompositionNeverOutranksDictionaryRow() {
        // A dictionary row for exactly the typed letters beats a composition with the same pinyin,
        // and beats a misreading of the typed syllable (nei typed, na read).
        val cases = listOf(
            "xingzhengsusonganjian" to "行政诉讼案件",
            "zhongguoxiandaishi" to "中国现代史",
            "kuangchanziyuanfa" to "矿产资源法",
            "shipingongyexiehui" to "食品工业协会",
            "shishicaozuoxitong" to "实时操作系统",
            "tudichengbaofa" to "土地承包法",
            "waiziqiyefa" to "外资企业法",
            "zhiyejiaoyufa" to "职业教育法",
            "neiji" to "内急",
            "neimen" to "内门",
            "neimian" to "内面",
            "neifan" to "内翻",
        )
        val broken = ArrayList<String>()
        for ((raw, want) in cases) {
            val top = decodeTop(raw)
            if (top.firstOrNull() != want) broken += "$raw -> want $want, got $top"
        }
        assertTrue("dictionary rows must beat compositions and misreadings: " + broken.joinToString("; "), broken.isEmpty())
    }

    @Test
    fun predictiveReadingsStillReachTop3() {
        // u-for-ü and far more frequent completions deliberately stay ahead of the exact word,
        // but the exact word must still be offered right behind them.
        val cases = listOf(
            "guolu" to "锅炉",
            "luyou" to "路由",
            "xiaolu" to "小路",
            "shuilu" to "水路",
            "lutu" to "路途",
            "youlu" to "右路",
            "bijia" to "比价",
            "qingqi" to "氢气",
            "tishen" to "替身",
            "jinxin" to "尽心",
            "zhizu" to "知足",
            "fuji" to "腹肌",
            "jibi" to "击毙",
            "manma" to "谩骂",
        )
        val broken = ArrayList<String>()
        for ((raw, want) in cases) {
            val top = decodeTop(raw, 3)
            if (want !in top) broken += "$raw -> want $want in top3, got $top"
        }
        assertTrue("exact words must stay reachable: ${broken.joinToString("; ")}", broken.isEmpty())
    }

    @Test
    fun learnedFragmentedWordNeverOutranksExactDictionaryWord() {
        val d = decoder()
        d.learn("感巨额", "gan ju e")
        val decoded = d.decode(
            "ganjue",
            fuzzy = false,
            touchHints = List(6) { "" },
            touchSamples = "ganjue".map { TouchSample(primary = it) },
        )
        assertEquals("感觉", decoded.candidates.first().text)
        assertEquals("gan'jue", decoded.preedit)
        val texts = decoded.candidates.take(8).map { it.text }
        assertTrue("learned fragment should still be offered: $texts", "感巨额" in decoded.candidates.map { it.text })
        assertTrue("learned fragment must not stay ahead of the exact word: $texts", texts.firstOrNull() == "感觉")
    }

    @Test
    fun bundledPhraseStatisticsAreLoaded() {
        val lm = LexiconTestEnv.shared.lm
        assertTrue("expected a broad real-corpus bigram table, got ${lm.bigramCount}", lm.bigramCount >= 250_000)
        assertTrue("expected a broad real-corpus trigram table, got ${lm.trigramCount}", lm.trigramCount >= 40_000)
        assertTrue("电子 -> 邮件 should have positive LM gain", lm.bigramGain("电子", "邮件") > 0.0)
        assertTrue("重新 -> 启动 should have positive LM gain", lm.bigramGain("重新", "启动") > 0.0)
        assertTrue("解决 -> 问题 should have positive LM gain", lm.bigramGain("解决", "问题") > 0.0)
    }

    @Test
    fun reproduceUserCase() {
        val out = File("build/reports/pinyin-probe.txt")
        out.parentFile?.mkdirs()
        val sb = StringBuilder()
        val d = decoder()
        for (raw in listOf("ganjue", "gan'jue", "ganju", "ganj", "jue", "gan", "g")) {
            val decoded = d.decode(raw, fuzzy = false)
            sb.appendLine("RAW=$raw preedit=${decoded.preedit}")
            decoded.candidates.take(8).forEachIndexed { index, c ->
                sb.appendLine("   #$index ${c.text} syl=[${c.syllables}] freq=${c.freq} consumed=${c.consumed}")
            }
        }
        out.writeText(sb.toString(), StandardCharsets.UTF_8)
    }
}
