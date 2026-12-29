package dev.cheng.keyboard.engine

import dev.cheng.keyboard.ime.emoji.emojisForPinyin
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import dev.cheng.keyboard.model.TouchSample
import java.time.LocalDateTime
import kotlin.math.ln

data class Decode(val preedit: String, val candidates: List<Candidate>)

class PinyinDecoder(syllables: Set<String>) {
    private val trie = SylTrie(syllables)
    private val fuzzyTrieCache = HashMap<FuzzyConfig, SylTrie>()
    private val syllableList = syllables.filter { syllable -> syllable.isNotEmpty() && syllable.all { it in 'a'..'z' } }

    @Volatile
    var lexicon: Lexicon = dev.cheng.keyboard.model.MemoryLexicon(emptyList())

    @Volatile
    var latin: LatinDecoder? = null

    @Volatile
    var poetry: PoetryIndex = PoetryIndex.Empty

    @Volatile
    var ngram: ChineseNgram = ChineseNgram.Empty

    @Volatile
    var lm: BinaryLM = BinaryLM.Empty

    @Volatile
    var gramLm: GramLM = GramLM.Empty

    @Volatile
    var glideVocab: List<Pair<String, Int>> = emptyList()

    fun allSyllables(): List<String> = syllableList

    fun hasExactLexiconWord(letters: String): Boolean = lexicon.exact(letters, 1).isNotEmpty()

    var nowProvider: () -> LocalDateTime = { LocalDateTime.now() }

    private val user = LinkedHashMap<String, UserWordRecord>()
    private val userBigrams = HashMap<String, MutableMap<String, Int>>()
    private val blockedWordsSet = LinkedHashSet<String>()

    private fun fuzzyTrieFor(config: FuzzyConfig): SylTrie {
        if (config.isEmpty) return trie
        val extra = fuzzyExtraAliases(config)
        if (extra.isEmpty()) return trie
        synchronized(fuzzyTrieCache) {
            return fuzzyTrieCache.getOrPut(config) {
                SylTrie(syllableList, extraAliases = extra)
            }
        }
    }

    private fun nowMillis(): Long =
        nowProvider().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun buildUserBoosts(records: List<UserWordRecord>, nowMs: Long): Map<String, Double> {
        if (records.isEmpty()) return emptyMap()
        val out = HashMap<String, Double>(records.size)
        for (record in records) {
            val boost = UserLearningPolicy.boost(record.evidence, record.updatedAt, nowMs)
            if (boost > 0.0) out[UserLearningPolicy.key(record.text, record.letters)] = boost
        }
        return out
    }

    fun decode(
        raw: String,
        fuzzy: Boolean,
        context: String = "",
        touchHints: List<String> = emptyList(),
        touchSamples: List<TouchSample?> = emptyList(),
        checkCurrent: () -> Unit = {},
    ): Decode = decode(
        raw = raw,
        fuzzy = fuzzy,
        context = context,
        touchHints = touchHints,
        touchSamples = touchSamples,
        checkCurrent = checkCurrent,
        fuzzyConfig = if (fuzzy) FuzzyConfig.All else FuzzyConfig.None,
    )

    fun decode(
        raw: String,
        fuzzy: Boolean,
        context: String = "",
        touchHints: List<String> = emptyList(),
        touchSamples: List<TouchSample?> = emptyList(),
        checkCurrent: () -> Unit = {},
        fuzzyConfig: FuzzyConfig,
    ): Decode {
        checkCurrent()
        val rawLettersOnly = raw.filter { it in 'a'..'z' || it in 'A'..'Z' }
        val text = raw.lowercase().filter { it in 'a'..'z' || it == '\'' }
        if (text.isEmpty()) return Decode("", emptyList())
        val letters = text.filter { it in 'a'..'z' }
        if (letters.isEmpty()) return Decode("'", emptyList())

        val effectiveFuzzy = if (fuzzy && !fuzzyConfig.isEmpty) fuzzyConfig else FuzzyConfig.None
        val useFuzzy = !effectiveFuzzy.isEmpty
        val activeTrie = if (useFuzzy) fuzzyTrieFor(effectiveFuzzy) else trie
        val segs = segmentPinyin(text, activeTrie)
        val full = segs.filter { !it.partial }
        val keepWritten = '\'' in text
        val explicitChunks = if (keepWritten) {
            text.trim('\'').split('\'').filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        val hasInternalSeparator = explicitChunks.size > 1
        val explicitInitialsOnly = hasInternalSeparator && explicitChunks.all { it in pinyinInitials }
        val open = segs.filter { seg ->
            seg.partial && seg.parts.isNotEmpty() &&
                (!activeTrie.isWord(seg.parts.last()) || (seg.parts.last().length == 1 && activeTrie.hasExtension(seg.parts.last())))
        }
        val minFullSyllables = full
            .filter { keepWritten || !shattersIncompleteTail(it.parts, activeTrie) }
            .minOfOrNull { it.parts.size }
            ?: if (open.isEmpty()) letters.length.coerceAtLeast(1) else Int.MAX_VALUE
        val cjkContext = extractTrailingCjk(context, maxChars = if (!gramLm.isEmpty) 7 else 4)
        val userRecords = user.values.toList()
        val blockedSnapshot = if (blockedWordsSet.isEmpty()) emptySet() else HashSet(blockedWordsSet)
        val book = Book(
            minFullSyllables = minFullSyllables,
            fullLength = letters.length,
            keepWritten = keepWritten,
            checkCurrent = checkCurrent,
            typedLetters = letters,
            userRecords = userRecords,
            userBoosts = buildUserBoosts(userRecords, nowMillis()),
            cjkContext = cjkContext,
            fuzzyConfig = effectiveFuzzy,
            blockedWords = blockedSnapshot,
        )

        val chosen = ArrayList<Seg>(6)
        for (seg in full) {
            if (chosen.size >= 4) break
            chosen += seg
        }
        var partials = 0
        for (seg in open) {
            if (partials >= 2) break
            chosen += seg
            partials++
        }

        val pinyin = ArrayList<Scored>()
        val blocks = chosen.map { seg -> book.rank(book.candidates(seg)) }
        val primaryIndex = blocks.indices.maxByOrNull { index ->
            blocks[index].maxOfOrNull { book.effective(it) } ?: Double.NEGATIVE_INFINITY
        } ?: -1
        val order = if (primaryIndex >= 0) {
            listOf(primaryIndex) + blocks.indices.filter { it != primaryIndex }
        } else {
            blocks.indices.toList()
        }
        for ((position, index) in order.withIndex()) {
            val seg = chosen[index]
            val leading = if (position == 0) book.rank(book.prefixes(seg)) else emptyList()
            pinyin += blocks[index]
            pinyin += leading
        }
        val rankedPinyin = book.rank(pinyin)

        val primarySeg = chosen.getOrNull(primaryIndex)
        val solid = primarySeg != null &&
            !primarySeg.partial &&
            primarySeg.parts.all { it.length >= 2 } &&
            rankedPinyin.isNotEmpty()
        val wholeAbbrev = if (
            solid ||
            letters.length !in 2..64 ||
            (hasInternalSeparator && !explicitInitialsOnly)
        ) {
            emptyList()
        } else {
            book.abbreviations(letters)
        }
        val mixedAbbrev = if (hasInternalSeparator || solid || letters.length !in 2..64) {
            emptyList()
        } else {
            book.mixedAbbreviations(letters)
        }

        var body = if (solid) rankedPinyin else book.rank(pinyin + wholeAbbrev + mixedAbbrev)
        val primary = primarySeg ?: full.firstOrNull() ?: open.firstOrNull()

        if (useFuzzy && primary != null) {
            val fuzzyTarget = if (!primary.partial) {
                primary
            } else if (primary.parts.size >= 2) {
                Seg(primary.parts.dropLast(1), partial = false)
            } else {
                null
            }
            if (fuzzyTarget != null) {
                val extra = book.fuzzy(fuzzyTarget)
                if (extra.isNotEmpty()) {
                    body = if (body.isEmpty()) extra else book.rank(body + extra)
                }
            }
        }

        val hadDirectFullOrAbbrevChinese = body.isNotEmpty()

        // Typo & transposition recovery
        val startsWithSyllable = trie.canonicalEndings(letters, 0).any { it.first >= 2 }
        val hasStrongExactAbbrev = wholeAbbrev.any { !it.opened && it.freq >= 200_000 }
        val topBodyFreq = body.firstOrNull()?.freq ?: 0
        val solidExactWord = rankedPinyin.firstOrNull {
            it.consumed == letters.length && !it.opened && it.pieces == 1
        }
        val weakSolidWord = solid && solidExactWord != null && solidExactWord.freq < 500
        val highConfidenceSolidRepair = solid && solidExactWord != null && solidExactWord.freq < 20_000
        val topSolidText = rankedPinyin.firstOrNull()?.text.orEmpty()
        val cleanOpenCompletion = open.any { seg ->
            seg.parts.size >= 2 &&
                seg.parts.last().length >= 2 &&
                seg.parts.all { it.length >= 2 && it !in shengmu } &&
                !activeTrie.isWord(seg.parts.last())
        }
        val cleanOpenLongTail = open.any { seg ->
            seg.parts.size >= 2 &&
                seg.parts.last().length >= 3 &&
                seg.parts.all { it.length >= 2 && it !in shengmu } &&
                !activeTrie.isWord(seg.parts.last())
        }
        val topSolidTailFreq = if (
            solid &&
            solidExactWord == null &&
            topSolidText.length >= 2 &&
            topBodyFreq <= 80_000
        ) {
            val tail = topSolidText.takeLast(2)
            lexicon.phraseFreqs(listOf(tail))[tail] ?: 0
        } else {
            Int.MAX_VALUE
        }
        val weakSolidComposition = solid &&
            solidExactWord == null &&
            letters.length >= 4 &&
            topBodyFreq <= 1_000_000 &&
            topSolidTailFreq < 10_000 &&
            (rankedPinyin.firstOrNull()?.text?.lastOrNull()?.toString() ?: "") !in clauseFinalParticles &&
            !cleanOpenCompletion
        val compositionSolidRepair = solid &&
            solidExactWord == null &&
            letters.length in 4..7 &&
            (body.firstOrNull()?.pieces ?: 1) >= 2 &&
            topBodyFreq <= 4_500_000 &&
            (body.firstOrNull()?.text?.lastOrNull()?.toString() ?: "") !in clauseFinalParticles &&
            !cleanOpenCompletion
        val noCleanReading = open.isEmpty() && pinyin.isEmpty() && wholeAbbrev.isEmpty()
        val abbrevOnlyReading = open.isEmpty() &&
            pinyin.isEmpty() &&
            wholeAbbrev.isNotEmpty() &&
            letters.length >= 4 &&
            topBodyFreq <= 1_000_000
        val hasCleanOpenedCompletion = body.any { it.opened && it.pieces == 1 }
        val cleanMidTyping = !solid &&
            body.isNotEmpty() &&
            (topBodyFreq >= 20_000 || hasCleanOpenedCompletion) &&
            ((body.firstOrNull()?.pieces ?: 1) == 1 || cleanOpenLongTail) &&
            cleanOpenCompletion
        val topBodyText = body.firstOrNull()?.text.orEmpty()
        val topBodyPhraseFreq = if (topBodyText.isNotEmpty()) {
            lexicon.phraseFreqs(listOf(topBodyText))[topBodyText] ?: 0
        } else {
            0
        }
        val cleanSingleInitial = !solid &&
            body.isNotEmpty() &&
            topBodyFreq >= 5_000 &&
            topBodyPhraseFreq >= 100 &&
            open.any { seg ->
                seg.parts.size >= 2 &&
                    seg.parts.last().length == 1 &&
                    seg.parts.last()[0] !in "aeiouv" &&
                    seg.parts.dropLast(1).all { it.length >= 2 && it !in shengmu && activeTrie.isWord(it) }
            }
        val weakComposedBody = !solid &&
            body.isNotEmpty() &&
            (body.firstOrNull()?.pieces ?: 1) >= 2 &&
            topBodyFreq <= 5_000_000 &&
            !cleanOpenCompletion
        val strongFuzzyRepair = useFuzzy && book.strongFuzzyRepair(body, letters)
        val hasInformativeTouch = hasInformativeTouchCandidates(letters, touchHints, touchSamples)
        val weakBoundaryComposition = !keepWritten &&
            !useFuzzy &&
            !hasInformativeTouch &&
            solid &&
            solidExactWord == null &&
            !cleanOpenCompletion &&
            letters.length in 4..18 &&
            (body.firstOrNull()?.pieces ?: 1) >= 2 &&
            topBodyFreq <= 5_000_000
        val highFrequencyBoundaryComposition = !keepWritten &&
            !useFuzzy &&
            !hasInformativeTouch &&
            solidExactWord == null &&
            !cleanOpenCompletion &&
            letters.length in 4..18 &&
            (body.firstOrNull()?.pieces ?: 1) >= 2 &&
            topBodyFreq > 5_000_000
        val shouldTryTypos = when {
            letters.length !in 2..22 -> false
            hasInternalSeparator -> false
            strongFuzzyRepair -> false
            cleanMidTyping || cleanSingleInitial -> false
            body.isEmpty() -> true
            pinyin.isEmpty() && wholeAbbrev.isEmpty() -> true
            weakSolidWord || weakSolidComposition || compositionSolidRepair -> true
            highConfidenceSolidRepair -> true
            noCleanReading || abbrevOnlyReading -> true
            !solid && letters.length >= 4 && pinyin.isEmpty() && startsWithSyllable && !hasStrongExactAbbrev -> true
            !solid && letters.length >= 3 && !book.hasMultiAbbrevInitials(letters, wholeAbbrev) -> true
            else -> false
        }
        val fragmentedBoundaryComposition = !shouldTryTypos &&
            !weakBoundaryComposition &&
            !highFrequencyBoundaryComposition &&
            !keepWritten &&
            !useFuzzy &&
            !hasInformativeTouch &&
            solidExactWord == null &&
            !solid &&
            open.any { it.parts.size >= 2 } &&
            (body.firstOrNull()?.pieces ?: 1) >= 2 &&
            !hasCleanOpenedCompletion &&
            !hasStrongExactAbbrev &&
            letters.length in 4..18
        val structuralMinFreq = when {
            (weakBoundaryComposition || fragmentedBoundaryComposition) && topBodyPhraseFreq == 0 -> 150_000
            else -> 320_000
        }
        val structuralRepairs = when {
            weakBoundaryComposition || highFrequencyBoundaryComposition ->
                book.weakStructuralRepairs(letters, structuralMinFreq, terminalFallback = false)
            fragmentedBoundaryComposition ->
                book.weakStructuralRepairs(letters, structuralMinFreq, terminalFallback = true)
            else -> emptyList()
        }
        val structuralBest = structuralRepairs.firstOrNull()
        if (structuralBest != null) {
            val alreadyVisibleFragmentRepair = fragmentedBoundaryComposition &&
                body.take(5).any { it.text == structuralBest.text }
            if (!alreadyVisibleFragmentRepair) {
                val withoutStructural = body.filter { it.text != structuralBest.text }
                val exposeAfterBest = (highFrequencyBoundaryComposition && !weakBoundaryComposition) ||
                    fragmentedBoundaryComposition
                body = if (exposeAfterBest) {
                    withoutStructural.toMutableList().also { items ->
                        items.add(minOf(1, items.size), structuralBest)
                    }
                } else {
                    listOf(structuralBest) + withoutStructural
                }
            }
        }
        if (shouldTryTypos && structuralBest == null) {
            val typoItems = book.typos(letters, touchHints, touchSamples).let { items ->
                if (weakSolidWord) {
                    items.filter {
                        it.freq >= 1_000_000 ||
                            (
                                it.freq >= 10_000 &&
                                    it.syllables.replace(" ", "").length > letters.length
                                )
                    }
                } else if (highConfidenceSolidRepair) {
                    items.filter { it.freq >= 1_000_000 }
                } else if (compositionSolidRepair) {
                    items.filter { it.freq >= 800_000 }
                } else if (abbrevOnlyReading) {
                    items.filter { it.freq >= 500_000 }
                } else {
                    items
                }
            }
            val insertionMinFreq = when {
                weakSolidWord -> 10_000
                highConfidenceSolidRepair -> 500_000
                weakComposedBody -> 500_000
                weakSolidComposition -> 1_000_000
                compositionSolidRepair -> 1_000_000
                abbrevOnlyReading -> 1_000_000
                noCleanReading -> 250_000
                cleanOpenCompletion -> 1_000_000
                else -> Int.MAX_VALUE
            }
            val hasExactReading = book.hasExactReading(body, letters)
            val hasUmlautReading = body.take(1).any { item ->
                item.syllables.split(' ').any { it == "lv" || it == "nv" }
            }
            val insertionItems = if (
                insertionMinFreq < Int.MAX_VALUE &&
                !(useFuzzy && hasExactReading) &&
                !hasUmlautReading
            ) {
                book.insertionRepairs(letters, insertionMinFreq)
            } else {
                emptyList()
            }
            val repaired = typoItems + insertionItems
            if (repaired.isNotEmpty()) {
                val combined = ArrayList<Scored>(body.size + repaired.size)
                combined.addAll(body)
                combined.addAll(repaired)
                body = book.rank(combined)
            }
        }
        val doubledLead = if (
            !hasInternalSeparator &&
            letters.length >= 3 &&
            letters[0] == letters[1] &&
            letters[0] !in "aeiouv"
        ) {
            book.doubleLeadRepairs(letters, 250_000)
        } else {
            emptyList()
        }
        if (doubledLead.isNotEmpty()) {
            val best = doubledLead.first()
            body = listOf(best) + body.filter { it.text != best.text }
        }
        val interiorDuplicate = if (!hasInternalSeparator && !solid && letters.length >= 4) {
            book.interiorDuplicateRepairs(letters, 500_000)
        } else {
            emptyList()
        }
        val bestInteriorDuplicate = interiorDuplicate.firstOrNull()
        if (
            bestInteriorDuplicate != null &&
            bestInteriorDuplicate.freq >= maxOf(500_000, topBodyPhraseFreq * 2)
        ) {
            body = listOf(bestInteriorDuplicate) + body.filter { it.text != bestInteriorDuplicate.text }
        }
        if (useFuzzy && body.isNotEmpty()) body = book.promoteFuzzyRepair(body, letters)
        val leadingStrongRepair = body.firstOrNull()?.let { top ->
            top.typo && top.freq >= 1_000_000
        } == true
        if (body.size > 2) {
            val particleAt = body.indexOfFirst { isPronounAh(it.text) }
            if (particleAt > 1) {
                val next = body.toMutableList()
                next.add(1, next.removeAt(particleAt))
                body = next
            }
        }

        // Longest valid Chinese prefix guarantee: never return empty when leading syllables are decodable.
        var fallbackPrefixSeg: Seg? = null
        if (body.isEmpty() && !hasInternalSeparator) {
            val prefixSegs = longestPrefixSegments(letters, trie)
            fallbackPrefixSeg = prefixSegs.firstOrNull()
            val prefixCandidates = ArrayList<Scored>()
            for (seg in prefixSegs) {
                prefixCandidates += book.candidates(seg)
                prefixCandidates += book.prefixes(seg)
            }
            body = book.rank(prefixCandidates)
        }

        if (!hasInternalSeparator && touchSamples.isNotEmpty() && letters.length >= 2) {
            val soft = book.softTouchVariants(letters, touchSamples)
            if (soft.isNotEmpty()) body = if (body.isEmpty()) soft else book.rank(body + soft)
        }

        if (cjkContext.isNotEmpty() && body.size > 1) {
            body = book.applyContext(body, cjkContext)
        }
        if (body.size > 1) {
            body = book.applyGrammar(body)
        }

        if (body.size > 1) {
            body = book.applyExactDominance(body, letters, hasInformativeTouch)
        }

        val single = primary != null && !primary.partial && primary.parts.size == 1 && body.isNotEmpty()
        val items = body.take(if (single) PinyinScoring.SINGLE_SYLLABLE_LIMIT else 40).toMutableList()
        if (!single) {
            val anchored = book.anchor(primary ?: fallbackPrefixSeg).ifEmpty {
                val anchorLetters = if (hasInternalSeparator) explicitChunks.first() else letters
                book.firstLetterAnchor(anchorLetters)
            }
            val shownTexts = items.mapTo(HashSet()) { it.text }
            items += anchored.filter { it.text !in shownTexts }
        }

        if ('\'' !in text) {
            val quick = quickExpressions(letters)
            if (quick.isNotEmpty()) {
                val insertAt = minOf(1, items.size)
                val deduped = quick.filter { expr -> items.none { it.text == expr } }
                    .map { expr -> Scored(expr, "", 500_000, 80.0, items.firstOrNull()?.preedit ?: letters, false, letters.length) }
                items.addAll(insertAt, deduped)
            }
        }

        // Inline English blending when LatinDecoder is attached
        val en = latin
        val exactWholeWord = body.firstOrNull { book.isExactWholeWord(it, letters) }
        val protectChineseExact = exactWholeWord != null && exactWholeWord.freq >= PinyinScoring.EXACT_MIN_FREQ
        val enHeadIndex = if (protectChineseExact) 1 else 0
        if (en != null && '\'' !in text && letters.length >= 2) {
            val typedCased = rawLettersOnly.ifEmpty { letters }
            val exactEnFreq = en.exactFreq(letters)
            val topZh = body.firstOrNull()
            val invertedInitialFull = topZh != null &&
                !solid &&
                topZh.preedit.indexOf('\'') == 1 &&
                topZh.preedit.substringAfter('\'').let { tail -> tail.length >= 2 && trie.isWord(tail) }
            val credibleEnOverAbbrev = !solid &&
                letters.length >= 3 &&
                exactEnFreq >= 12_000 &&
                !trie.hasPrefix(letters, 0) &&
                (topZh?.freq ?: 0) < 800_000
            val strongZhPrefix = trie.hasPrefix(letters, 0) &&
                topZh != null &&
                !topZh.typo &&
                topZh.freq >= 500_000 &&
                exactEnFreq < 20_000
            val strongOpenedZh = topZh != null &&
                open.isNotEmpty() &&
                topZh.text.length >= 2 &&
                topZh.pieces == 1 &&
                !topZh.typo &&
                topZh.freq >= 200_000 &&
                exactEnFreq in 100_000..499_999 &&
                topZh.freq >= exactEnFreq &&
                topZh.freq <= exactEnFreq * 2
            val strongZh = solid || strongZhPrefix || (
                topZh != null &&
                    topZh.opened &&
                    topZh.freq >= 200_000 &&
                    open.isNotEmpty()
                ) || (
                topZh != null &&
                    !credibleEnOverAbbrev &&
                    !topZh.typo &&
                    !topZh.opened &&
                    topZh.pieces == 1 &&
                    !invertedInitialFull &&
                    topZh.freq >= 12_000
                ) || strongOpenedZh
            if (!strongZh && !leadingStrongRepair && exactEnFreq > 0) {
                val enSource = en.suggest(letters).filter { it.freq >= 50 || it.text.equals(letters, ignoreCase = true) }.take(2)
                val enItems = enSource.map { cand ->
                    val cased = applyCase(cand.text, typedCased)
                    Scored(cased, "", cand.freq, 200.0, typedCased, false, letters.length)
                }.filter { cand -> items.none { it.text.equals(cand.text, ignoreCase = true) } }
                if (enItems.isNotEmpty()) {
                    items.addAll(minOf(enHeadIndex, items.size), enItems)
                }
            } else if (
                !hadDirectFullOrAbbrevChinese &&
                !leadingStrongRepair &&
                (exactEnFreq > 0 || (full.isEmpty() && open.isEmpty()))
            ) {
                val enSource = if (exactEnFreq > 0) {
                    en.suggest(letters).take(3)
                } else {
                    en.suggest(letters).filter { it.freq >= 50 && it.text.startsWith(letters) }.take(2)
                }
                val enItems = enSource.map { cand ->
                    val cased = applyCase(cand.text, typedCased)
                    Scored(cased, "", cand.freq, 200.0, typedCased, false, letters.length)
                }.filter { cand -> items.none { it.text.equals(cand.text, ignoreCase = true) } }
                if (enItems.isNotEmpty()) {
                    items.addAll(minOf(enHeadIndex, items.size), enItems)
                }
            } else if (letters.length >= 2 && (exactEnFreq >= 1_000 || (exactEnFreq > 0 && rawLettersOnly.any { it.isUpperCase() }))) {
                val cased = applyCase(letters, typedCased)
                if (items.none { it.text.equals(cased, ignoreCase = true) }) {
                    val hasUpper = rawLettersOnly.any { it.isUpperCase() }
                    val insertAt = minOf(if (hasUpper) 2 else 3, items.size)
                    items.add(insertAt, Scored(cased, "", exactEnFreq, 50.0, typedCased, false, letters.length))
                }
            }
        }

        if (
            poetry.size > 0 &&
            letters.length in PoetryIndex.MIN_INITIALS..PoetryIndex.MAX_INITIALS &&
            (solidExactWord?.freq ?: 0) < 50_000 &&
            (latin?.exactFreq(letters) ?: 0) < 50_000
        ) {
            val poems = poetry.exact(letters)
            if (poems.isNotEmpty()) {
                val poemTexts = poems.mapTo(HashSet()) { it.text }
                items.removeAll { it.text in poemTexts }
                items.addAll(
                    0,
                    poems.map { line ->
                        Scored(
                            text = line.text,
                            syllables = "",
                            freq = 500_000,
                            score = 420.0,
                            preedit = text,
                            typo = false,
                            consumed = letters.length,
                        )
                    },
                )
            }
        }

        if (minFullSyllables == 1 && !keepWritten && items.size > 1) {
            val surfaced = PinyinScoring.surfaceZeroInitialDualWord(items, letters)
            if (surfaced !== items) {
                items.clear()
                items.addAll(surfaced)
            }
        }

        if ('\'' !in text && letters.length >= 2 && items.isNotEmpty()) {
            val emojis = emojisForPinyin(letters, items.firstOrNull()?.text)
            if (emojis.isNotEmpty()) {
                val existingTexts = items.mapTo(HashSet()) { it.text }
                val basePreedit = items.first().preedit
                val emojiItems = emojis
                    .filter { it !in existingTexts }
                    .map { emoji ->
                        Scored(
                            text = emoji,
                            syllables = "",
                            freq = 100,
                            score = 10.0,
                            preedit = basePreedit,
                            typo = false,
                            consumed = letters.length,
                        )
                    }
                if (emojiItems.isNotEmpty()) {
                    items.addAll(minOf(5, items.size), emojiItems)
                }
            }
        }

        val best = items.firstOrNull()
        val preedit = if (keepWritten) {
            text
        } else when {
            best == null -> chosen.firstOrNull()?.parts?.joinToString("'") ?: letters
            best.typo -> letters
            best.consumed in 1 until letters.length -> {
                val tail = letters.substring(best.consumed)
                "${best.preedit}'$tail"
            }
            else -> best.preedit
        }
        val shown = if (text.endsWith("'") && !preedit.endsWith("'")) "$preedit'" else preedit
        val distinctItems = items.distinctBy { it.text }
        return Decode(shown, distinctItems.map { Candidate(it.text, it.syllables, it.freq, it.consumed) })
    }

    fun associate(text: String): List<Candidate> {
        if (text.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val out = ArrayList<Candidate>(24)

        val ctx = extractTrailingCjk(text, maxChars = 4)
        for (len in minOf(4, ctx.length) downTo 1) {
            val suffix = ctx.takeLast(len)
            userBigrams[suffix]?.entries
                ?.sortedByDescending { it.value }
                ?.take(6)
                ?.forEach { (nextText, count) ->
                    if (nextText.isNotEmpty() && nextText !in blockedWordsSet && seen.add(nextText)) {
                        out += Candidate(nextText, "", 1_000_000 + count * 1000)
                    }
                }
        }

        val now = nowMillis()
        user.values.asSequence()
            .filter { it.text.startsWith(text) && it.text.length > text.length && it.text !in blockedWordsSet }
            .sortedByDescending { ln(UserLearningPolicy.USER_BASE_FREQ.toDouble()) + UserLearningPolicy.boost(it.evidence, it.updatedAt, now) }
            .take(8)
            .forEach { record ->
                val tail = record.text.removePrefix(text)
                if (tail.isNotEmpty() && seen.add(tail)) {
                    out += Candidate(tail, record.syllables, UserLearningPolicy.USER_BASE_FREQ)
                }
            }

        lexicon.phrasesStarting(text, 20).forEach { row ->
            val tail = row.text.removePrefix(text)
            if (tail.isNotEmpty() && row.text !in blockedWordsSet && seen.add(tail)) {
                out += Candidate(tail, row.syllables, row.freq)
            }
        }

        if (out.size < 24) {
            for (hint in ChineseLM.associationHints(text, ngram, lm)) {
                if (hint != text && hint !in blockedWordsSet && seen.add(hint)) {
                    out += Candidate(hint, "", 500_000 - out.size)
                    if (out.size >= 24) break
                }
            }
        }
        return out
    }

    fun nextLetterPriors(raw: String, @Suppress("UNUSED_PARAMETER") context: String = ""): FloatArray {
        val cleaned = raw.lowercase().filter { it in 'a'..'z' || it == '\'' }
        if (cleaned.isEmpty()) return baseInitialPriors()
        val chunk = cleaned.substringAfterLast('\'')
        if (chunk.isEmpty()) return baseInitialPriors()
        var sub: String? = null
        val maxLen = minOf(6, chunk.length)
        for (len in maxLen downTo 1) {
            val candidate = chunk.substring(chunk.length - len)
            if (trie.hasPrefix(candidate, 0) || trie.canonicalOf(candidate) != null) {
                sub = candidate
                break
            }
        }
        if (sub == null) return FloatArray(26)
        val out = FloatArray(26) { -0.30f }
        for (ch in trie.continuationLetters(sub)) {
            if (ch in 'a'..'z') out[ch - 'a'] = 0.85f
        }
        if (trie.canonicalOf(sub) != null) {
            for (ch in trie.initialLetters()) {
                if (ch in 'a'..'z') {
                    val idx = ch - 'a'
                    out[idx] = maxOf(out[idx], 0.30f)
                }
            }
        }
        return out
    }

    private fun baseInitialPriors(): FloatArray {
        val out = FloatArray(26)
        for (ch in "iuv") out[ch - 'a'] = -0.30f
        for (ch in "aeo") out[ch - 'a'] = 0.10f
        for (ch in "bpmfdtnlgkhjqxzcsryw") out[ch - 'a'] = 0.20f
        return out
    }

    /** Explicit learning: evidence-bounded and kept separate from corpus frequency. */
    fun learn(text: String, syllables: String, prevContext: String = ""): Int {
        val record = learnWord(text, syllables, prevContext) ?: return 0
        return record.evidence
    }

    fun learnWord(text: String, syllables: String, prevContext: String = ""): UserWordRecord? {
        val spelling = UserLearningPolicy.normalizeSyllables(syllables)
        val letters = UserLearningPolicy.lettersOf(spelling)
        if (text.isBlank() || letters.isBlank()) return null
        val cleaned = text.trim()
        blockedWordsSet.remove(cleaned)
        val key = UserLearningPolicy.key(cleaned, letters)
        val now = nowMillis()
        val next = UserLearningPolicy.reinforce(user[key], cleaned, spelling, now) ?: return null
        user.remove(key)
        user[key] = next
        pruneUser(now)
        val ctx = extractTrailingCjk(prevContext, maxChars = 4)
        if (ctx.isNotEmpty()) learnBigram(ctx, cleaned)
        return user[key]
    }

    /** Implicit commits only update bounded context statistics; no user word is created or boosted. */
    fun observeWord(text: String, syllables: String, prevContext: String = ""): List<Triple<String, String, Int>> {
        if (text.isBlank() || syllables.isBlank()) return emptyList()
        val ctx = extractTrailingCjk(prevContext, maxChars = 4)
        if (ctx.isEmpty()) return emptyList()
        return learnBigram(ctx, text)
    }

    private fun pruneUser(now: Long) {
        val kept = UserLearningPolicy.prune(user.values, now)
        if (kept.size == user.size) return
        val ids = kept.mapTo(HashSet()) { UserLearningPolicy.key(it.text, it.letters) }
        val iterator = user.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key !in ids) iterator.remove()
        }
    }

    fun userWordRecords(): List<UserWordRecord> = user.values.toList()

    fun learnBigram(prevContext: String, text: String): List<Triple<String, String, Int>> {
        val ctx = extractTrailingCjk(prevContext, maxChars = 4)
        if (ctx.isEmpty() || text.isBlank() || extractTrailingCjk(text, maxChars = 8) != text) return emptyList()
        val keys = buildSet {
            add(ctx)
            if (ctx.length > 2) add(ctx.takeLast(2))
        }
        val updated = ArrayList<Triple<String, String, Int>>(keys.size)
        for (k in keys) {
            val bucket = userBigrams.getOrPut(k) { HashMap() }
            val nextCount = UserLearningPolicy.cappedBigramCount(bucket[text] ?: 0)
            bucket[text] = nextCount
            updated += Triple(k, text, nextCount)
        }
        UserLearningPolicy.trimBigrams(userBigrams)
        return updated
    }

    fun bigramEntriesFor(prevContext: String, text: String): List<Triple<String, String, Int>> {
        val ctx = extractTrailingCjk(prevContext, maxChars = 4)
        if (ctx.isEmpty()) return emptyList()
        val keys = buildSet {
            add(ctx)
            if (ctx.length > 2) add(ctx.takeLast(2))
        }
        return keys.mapNotNull { k ->
            val count = userBigrams[k]?.get(text) ?: return@mapNotNull null
            Triple(k, text, count)
        }
    }

    fun loadUserBigrams(entries: List<Triple<String, String, Int>>) {
        userBigrams.clear()
        for ((prev, next, count) in entries) {
            if (prev.isBlank() || next.isBlank() || count <= 0) continue
            val bucket = userBigrams.getOrPut(prev) { HashMap() }
            bucket[next] = minOf(UserLearningPolicy.MAX_BIGRAM_COUNT, maxOf(bucket[next] ?: 0, count))
        }
        UserLearningPolicy.trimBigrams(userBigrams)
    }

    fun forget(text: String): Boolean {
        if (text.isBlank()) return false
        val removedWord = user.values.removeAll { it.text == text }
        var removedBigram = userBigrams.remove(text) != null
        for (bucket in userBigrams.values) {
            if (bucket.remove(text) != null) removedBigram = true
        }
        return removedWord || removedBigram
    }

    /** Suppresses a multi-character system dictionary word from candidate lists. */
    fun blockWord(text: String): Boolean {
        val cleaned = text.trim()
        if (cleaned.codePointCount(0, cleaned.length) < 2) return false
        user.values.removeAll { it.text == cleaned }
        return blockedWordsSet.add(cleaned)
    }

    fun unblockWord(text: String): Boolean = blockedWordsSet.remove(text.trim())

    fun blockedWords(): Set<String> = blockedWordsSet.toSet()

    fun loadBlockedWords(words: Collection<String>) {
        blockedWordsSet.clear()
        for (w in words) {
            val cleaned = w.trim()
            if (cleaned.codePointCount(0, cleaned.length) >= 2) {
                blockedWordsSet += cleaned
            }
        }
    }

    fun loadUser(rows: List<LexRow>) {
        loadUserEntries(rows.mapNotNull { UserLearningPolicy.fromLegacyRow(it) })
    }

    fun loadUserEntries(entries: List<UserWordRecord>) {
        val kept = UserLearningPolicy.prune(entries, nowMillis())
        user.clear()
        for (record in kept) {
            user[UserLearningPolicy.key(record.text, record.letters)] = record
        }
    }

    fun clearUser() {
        user.clear()
        userBigrams.clear()
        blockedWordsSet.clear()
    }

    private fun quickExpressions(letters: String): List<String> =
        ChineseLM.quickPhrases(letters, nowProvider())

    private inner class Book(
        private val minFullSyllables: Int,
        private val fullLength: Int,
        private val keepWritten: Boolean,
        private val checkCurrent: () -> Unit,
        private val typedLetters: String = "",
        private val userRecords: List<UserWordRecord> = emptyList(),
        private val userBoosts: Map<String, Double> = emptyMap(),
        private val cjkContext: String = "",
        private val fuzzyConfig: FuzzyConfig = FuzzyConfig.None,
        private val blockedWords: Set<String> = emptySet(),
    ) {
        private val cache = HashMap<String, List<LexRow>>()
        private val abbrevCache = HashMap<String, List<LexRow>>()
        private val lmIdCache = HashMap<String, Int>(64)

        private fun lmWordId(word: String): Int {
            if (lm.isEmpty || word.isEmpty()) return -1
            return lmIdCache.getOrPut(word) { lm.wordId(word) }
        }

        private fun isBlocked(text: String): Boolean =
            blockedWords.isNotEmpty() && text in blockedWords && text.codePointCount(0, text.length) >= 2

        private fun filterBlocked(rows: List<LexRow>): List<LexRow> {
            if (blockedWords.isEmpty() || rows.isEmpty()) return rows
            return rows.filterNot { isBlocked(it.text) }
        }

        fun candidates(seg: Seg): List<Scored> {
            checkCurrent()
            if (seg.partial && seg.parts.isNotEmpty() && !trie.isWord(seg.parts.last())) {
                return opened(seg)
            }
            val preedit = seg.parts.joinToString("'")
            val used = typedLength(seg.parts)
            val shattered = !keepWritten && !seg.partial && shattersIncompleteTail(seg.parts, trie)
            val items = ArrayList<Scored>()
            val fetch = if (seg.parts.size == 1) PinyinScoring.SINGLE_SYLLABLE_LIMIT else 40
            val exactRows = spell(seg.parts, boostUser = true, limit = fetch)
            for ((idx, row) in exactRows.withIndex()) {
                val whole = if (!seg.partial && seg.parts.size >= 3 && row.text.codePointCount(0, row.text.length) >= 3) {
                    PinyinScoring.FULL_WORD_BONUS
                } else {
                    0.0
                }
                val k = seg.parts.size.coerceAtLeast(1)
                val tailHomophoneAdj = if (idx >= 2 && k >= 2 && row.freq < 50_000) -0.35 * (idx - 1) * k * k else 0.0
                items += scored(row, PinyinScoring.wordScore(row.text, row.freq) + whole + tailHomophoneAdj, preedit, false, used, shatteredTail = shattered)
            }
            if (seg.parts.size >= 2) {
                for ((altParts, penPerSyl) in phoneticVariants(seg.parts)) {
                    val whole = if (!seg.partial && altParts.size >= 3) PinyinScoring.FULL_WORD_BONUS else 0.0
                    val count = altParts.size
                    val pen = count * count * penPerSyl
                    for (row in spell(altParts, boostUser = true, limit = 16)) {
                        items += scored(row, PinyinScoring.wordScore(row.text, row.freq) + whole - pen, preedit, false, used, shatteredTail = shattered)
                    }
                }
            }
            for (piece in cover(seg.parts)) {
                if (piece.text.isEmpty()) continue
                items += Scored(piece.text, piece.syllables, piece.freq, piece.score, preedit, false, used, piece.pieces, shatteredTail = shattered)
            }
            if ((seg.partial || seg.parts.size >= 2 || items.isEmpty()) && seg.parts.isNotEmpty() && trie.hasExtension(seg.parts.last())) {
                val codaSplit = !seg.partial &&
                    seg.parts.size >= 2 &&
                    trie.canonicalOf(seg.parts[seg.parts.lastIndex - 1] + seg.parts.last()) != null
                if (!codaSplit && !shattered) {
                    items += opened(seg)
                }
            }
            return items
        }

        fun prefixes(seg: Seg): List<Scored> {
            val completeParts = if (seg.partial) seg.parts.dropLast(1) else seg.parts
            if (completeParts.isEmpty()) return emptyList()
            val maxEnd = if (seg.partial) completeParts.size else completeParts.size - 1
            if (maxEnd < 1) return emptyList()
            val items = ArrayList<Scored>()
            for (end in maxEnd downTo 1) {
                val head = completeParts.subList(0, end)
                val direct = spell(head, boostUser = true).firstOrNull() ?: continue
                items += scored(
                    direct,
                    PinyinScoring.wordScore(direct.text, direct.freq),
                    head.joinToString("'"),
                    false,
                    typedLength(head),
                )
                if (items.size >= 3) break
            }
            if (seg.partial && completeParts.size >= 2) {
                val fullHeadLen = typedLength(completeParts)
                if (items.none { it.consumed == fullHeadLen }) {
                    val composed = cover(completeParts).firstOrNull()
                    if (composed != null && composed.text.isNotEmpty()) {
                        items.add(
                            0,
                            Scored(
                                composed.text,
                                composed.syllables,
                                composed.freq,
                                composed.score - 2.0,
                                completeParts.joinToString("'"),
                                false,
                                fullHeadLen,
                                composed.pieces,
                            ),
                        )
                    }
                }
            }
            return items
        }

        fun abbreviations(letters: String): List<Scored> {
            val items = ArrayList<Scored>()
            if (letters.length in 2..8) {
                val directPreedit = letters.toCharArray().joinToString("'")
                for (row in initialsQuery(letters, 64, exactOnly = true)) {
                    val parts = row.syllables.split(' ')
                    val count = parts.size.coerceAtLeast(1)
                    var penalty = count * 2.6
                    var cursor = 0
                    for (part in parts) {
                        val typedLen = if (part.startsWith("zh") || part.startsWith("ch") || part.startsWith("sh")) 2 else 1
                        val typed = if (cursor + typedLen <= letters.length) {
                            letters.substring(cursor, cursor + typedLen)
                        } else {
                            ""
                        }
                        if ('v' !in typed && part.length >= 2 && part[1] == 'v') {
                            penalty += count * 4.5
                        }
                        cursor += typedLen
                    }
                    items += scored(
                        row,
                        PinyinScoring.wordScore(row.text, row.freq) - penalty,
                        directPreedit,
                        false,
                        letters.length,
                    )
                }
            }
            val paths = tokenPaths(letters)
            for (token in paths) {
                if (token.size > 12) continue
                if (shattersIncompleteTail(token, trie)) continue
                if (token.indices.any { idx ->
                        idx > 0 &&
                            token[idx].length == 1 &&
                            token[idx][0] in "aeiouv" &&
                            trie.canonicalOf(token[idx - 1] + token[idx]) == null &&
                            trie.hasPrefix(token[idx - 1] + token[idx], 0)
                    }) continue
                val shortened = token.count { it.length < 2 || !trie.isWord(it) }
                if (shortened == 0) continue
                val key = buildString { for (part in token) append(part[0]) }
                val rows = initialsQuery(key, 64, exactOnly = false)
                for (row in rows) {
                    val parts = row.syllables.split(' ')
                    if (parts.size < token.size || parts.size > token.size + 2) continue
                    if (!fits(parts, token)) continue
                    val extra = parts.size - token.size
                    val pCount = parts.size.coerceAtLeast(1)
                    var penalty = pCount * (2.6 * shortened + 4.2 * extra)
                    for (index in token.indices) {
                        val syllable = parts[index]
                        if ('v' !in token[index] && syllable.length >= 2 && syllable[1] == 'v') penalty += pCount * 4.5
                    }
                    items += scored(
                        row,
                        PinyinScoring.wordScore(row.text, row.freq) - penalty,
                        token.joinToString("'"),
                        false,
                        letters.length,
                        opened = extra > 0,
                        untyped = if (extra > 0) 1 else 0,
                    )
                }
            }
            return items
        }

        fun mixedAbbreviations(letters: String): List<Scored> {
            data class AbbrevPiece(
                val text: String,
                val syllables: String,
                val freq: Int,
                val linearScore: Double,
                val hasMulti: Boolean,
                val pieces: Int,
                val extra: Int,
                val lastWord: String = "",
                val prevWord: String = "",
            )

            val items = ArrayList<Scored>()
            val paths = tokenPaths(letters)
            for (token in paths) {
                if (token.size !in 2..20) continue
                val shortenedCount = token.count { it.length < 2 || !trie.isWord(it) }
                if (shortenedCount == 0) continue
                val lastTok = token.last()
                if (shortenedCount == 1 && (lastTok.length < 2 || !trie.isWord(lastTok)) && trie.hasExtension(lastTok)) {
                    continue
                }
                if (token.any { (it.length < 2 || !trie.isWord(it)) && it[0] in "aeiouv" }) continue
                if (shattersIncompleteTail(token, trie)) continue

                val dp = Array(token.size + 1) { ArrayList<AbbrevPiece>() }
                dp[0].add(AbbrevPiece("", "", 0, 0.0, false, pieces = 0, extra = 0))
                val maxSpan = minOf(5, token.size)

                for (end in 1..token.size) {
                    val found = ArrayList<AbbrevPiece>()
                    for (start in maxOf(0, end - maxSpan) until end) {
                        if (token.size >= 2 && start == 0 && end == token.size) continue
                        if (dp[start].isEmpty()) continue
                        val span = token.subList(start, end)
                        val spanShortened = span.count { it.length < 2 || !trie.isWord(it) }
                        val allowSingleShort = span.size == 1 && (
                            (start == 0 && token.size >= 3) ||
                                (end == token.size && start >= 2)
                            )
                        val candidatesForSpan: List<Triple<LexRow, Double, Int>> = when {
                            spanShortened == 0 -> {
                                val sLen = span.size
                                val cohesion = 1.4 * (sLen - 1).coerceAtLeast(0)
                                spell(span, boostUser = (start == 0 && end == token.size)).take(3).map { row ->
                                    val singlePen = when {
                                        sLen != 1 || token.size <= 1 -> 0.0
                                        start > 0 && row.text in grammaticalParticles -> 1.4
                                        else -> 5.2
                                    }
                                    Triple(row, sLen * ln(row.freq.coerceAtLeast(1).toDouble()) + cohesion - singlePen, 0)
                                }
                            }
                            span.size == 1 && allowSingleShort -> {
                                val prefixHasShort = start > 0 && token.subList(0, start).any { it.length < 2 || !trie.isWord(it) }
                                charsOf(span[0]).take(6).map { row ->
                                    val umlautPen = if ('v' !in span[0] && row.syllables.length >= 2 && row.syllables[1] == 'v') 5.0 else 0.0
                                    val clauseEndAdj = if (end == token.size && token.size >= 3 && row.text == "把") -1.8 else 0.0
                                    val particleBonus = if (end == token.size && start >= 2 && row.text in clauseFinalParticles) 2.0 else 0.0
                                    val chainedShortPen = if (prefixHasShort && row.text !in clauseFinalParticles) 4.5 else 0.0
                                    Triple(
                                        row,
                                        ln(row.freq.coerceAtLeast(1).toDouble()) - 5.2 - umlautPen - chainedShortPen + clauseEndAdj + particleBonus,
                                        0,
                                    )
                                }
                            }
                            span.size >= 2 -> abbrevSpanLinear(span, allowOneExtra = (end == token.size)).take(24)
                            else -> emptyList()
                        }
                        if (candidatesForSpan.isEmpty()) continue
                        val isMultiSpan = span.size >= 2
                        for (prev in dp[start]) {
                            val stepPen = if (prev.pieces == 0) 0.0 else 5.5
                            val prevIsDay = prev.text in dayPrefixes
                            for ((row, spanScore, spanExtra) in candidatesForSpan) {
                                val collocationBonus = if (prevIsDay && row.text in dayCollocations) 4.2 else 0.0
                                val transitionBonus = if (prev.text.isEmpty()) {
                                    0.0
                                } else {
                                    ChineseLM.transitionBonus(prev.prevWord, prev.lastWord, row.text, ngram, lm, fullPrevText = prev.text) + userBigramTransition(prev.text, row.text)
                                }
                                found += AbbrevPiece(
                                    prev.text + row.text,
                                    joinSyl(prev.syllables, row.syllables),
                                    if (prev.text.isEmpty()) row.freq else minOf(prev.freq, row.freq),
                                    prev.linearScore + spanScore + collocationBonus + transitionBonus - stepPen,
                                    prev.hasMulti || isMultiSpan,
                                    prev.pieces + 1,
                                    prev.extra + spanExtra,
                                    lastWord = row.text,
                                    prevWord = prev.lastWord,
                                )
                            }
                        }
                    }
                    val dedup = LinkedHashMap<String, AbbrevPiece>()
                    for (cand in found) {
                        if (cand.text.isEmpty()) continue
                        val existing = dedup[cand.text]
                        if (existing == null || cand.linearScore > existing.linearScore) dedup[cand.text] = cand
                    }
                    dp[end] = ArrayList(dedup.values.sortedByDescending { it.linearScore }.take(6))
                }

                val preedit = token.joinToString("'")
                for (piece in dp[token.size]) {
                    if (piece.text.isNotEmpty() && piece.hasMulti) {
                        val totalK = (token.size + piece.extra).coerceAtLeast(1)
                        val multiPieceAdj = if (piece.pieces > 1) 2.6 + 0.75 * (piece.pieces - 2).coerceAtLeast(0) else 0.0
                        val avgPerSyl = piece.linearScore / totalK.toDouble() - multiPieceAdj
                        val mappedScore = totalK.toDouble() * totalK * avgPerSyl +
                            PinyinScoring.FRAGMENT_PENALTY * (piece.pieces - 1).coerceAtLeast(0)
                        items += Scored(
                            piece.text,
                            piece.syllables,
                            piece.freq,
                            mappedScore,
                            preedit,
                            false,
                            letters.length,
                            pieces = piece.pieces.coerceAtLeast(1),
                            opened = piece.extra > 0,
                            untyped = if (piece.extra > 0) 1 else 0,
                        )
                    }
                }
            }
            return items
        }

        private fun abbrevSpanLinear(span: List<String>, allowOneExtra: Boolean): List<Triple<LexRow, Double, Int>> {
            val key = buildString { for (part in span) append(normalizePrefix(part)[0]) }
            val shortened = span.count { it.length < 2 || !trie.isWord(it) }
            val maxParts = if (allowOneExtra) span.size + 1 else span.size
            val out = ArrayList<Triple<LexRow, Double, Int>>()
            val exactLimit = if (key.length == 2) 160 else 80
            val candidateRows = if (allowOneExtra) {
                (initialsQuery(key, exactLimit, exactOnly = true) + initialsQuery(key, 64, exactOnly = false))
                    .distinctBy { it.text to it.syllables }
            } else {
                initialsQuery(key, exactLimit, exactOnly = true)
            }
            for (row in candidateRows) {
                val parts = row.syllables.split(' ')
                if (parts.size < span.size || parts.size > maxParts) continue
                if (!fits(parts, span)) continue
                val extra = parts.size - span.size
                var linearPen = 4.2 * shortened + 4.5 * extra
                for (index in span.indices) {
                    val syllable = parts[index]
                    if ('v' !in span[index] && syllable.length >= 2 && syllable[1] == 'v') linearPen += 4.5
                }
                val pCount = parts.size
                val cohesion = 0.8 * (pCount - 1).coerceAtLeast(0)
                out += Triple(row, pCount * ln(row.freq.coerceAtLeast(1).toDouble()) + cohesion - linearPen, extra)
            }
            return out.sortedByDescending { it.second }
        }

        private fun baseUserRow(record: UserWordRecord): LexRow =
            LexRow(record.text, record.syllables, record.letters, UserLearningPolicy.USER_BASE_FREQ)

        private fun rowOrder(row: LexRow): Double {
            val boost = userBoosts[UserLearningPolicy.key(row.text, row.letters)] ?: 0.0
            return ln(row.freq.coerceAtLeast(1).toDouble()) + boost
        }

        private fun mergeUserRows(dict: List<LexRow>, extra: List<LexRow>): List<LexRow> {
            if (extra.isEmpty()) return dict
            val merged = LinkedHashMap<String, LexRow>(dict.size + extra.size)
            for (row in dict) merged[row.text] = row
            for (row in extra) if (row.text !in merged) merged[row.text] = row
            return merged.values.sortedByDescending { rowOrder(it) }
        }

        private fun initialsQuery(key: String, limit: Int, exactOnly: Boolean): List<LexRow> {
            checkCurrent()
            return abbrevCache.getOrPut("$exactOnly:$limit:$key") {
                val dict = filterBlocked(lexicon.byInitials(key, limit, exactOnly = exactOnly))
                val fromUser = userRecords.filter { record ->
                    !isBlocked(record.text) &&
                        dev.cheng.keyboard.model.initialsOf(record.syllables).let { init ->
                            if (exactOnly) init == key else init.startsWith(key)
                        }
                }.map { baseUserRow(it) }
                val merged = LinkedHashMap<String, LexRow>()
                for (row in dict) merged[row.text + "\u0000" + row.syllables] = row
                for (row in fromUser) merged.putIfAbsent(row.text + "\u0000" + row.syllables, row)
                merged.values
                    .sortedWith(
                        compareByDescending<LexRow> { dev.cheng.keyboard.model.initialsOf(it.syllables) == key }
                            .thenByDescending { rowOrder(it) },
                    )
                    .take(limit)
            }
        }

        fun effective(item: Scored): Double =
            PinyinScoring.effective(item, minFullSyllables, fullLength, userBoosts)

        fun fuzzy(seg: Seg): List<Scored> {
            if (seg.parts.isEmpty() || fuzzyConfig.isEmpty) return emptyList()
            val used = typedLength(seg.parts)
            val count = seg.parts.size
            val maxSubSyls = minOf(if (count <= 6) 3 else 4, count)
            val maxEdits = minOf(if (count <= 6) 4 else 6, count)
            val beamWidth = if (count <= 6) 18 else 12
            data class FuzzyPath(val parts: List<String>, val subSyls: Int, val featureEdits: Int)
            var beam = listOf(FuzzyPath(emptyList(), 0, 0))
            for (part in seg.parts) {
                val options = LinkedHashMap<String, Int>()
                for ((variant, dist) in expandSyllableWithCost(part, fuzzyConfig)) {
                    val canonical = trie.canonicalOf(variant) ?: continue
                    val prev = options[canonical]
                    if (prev == null || dist < prev) options[canonical] = dist
                    if (options.size >= 4) break
                }
                if (options.isEmpty()) return emptyList()
                val nextBeam = ArrayList<FuzzyPath>(beam.size * options.size)
                for (prefix in beam) {
                    for ((alt, dist) in options) {
                        val nextSub = prefix.subSyls + if (dist > 0) 1 else 0
                        val nextEdits = prefix.featureEdits + dist
                        if (nextSub > maxSubSyls || nextEdits > maxEdits) continue
                        nextBeam += FuzzyPath(prefix.parts + alt, nextSub, nextEdits)
                    }
                }
                nextBeam.sortWith(compareBy<FuzzyPath> { it.featureEdits }.thenBy { it.subSyls })
                beam = nextBeam.take(beamWidth)
            }

            val items = ArrayList<Scored>()
            for (path in beam) {
                if (path.featureEdits == 0) continue
                val parts = path.parts
                val preedit = parts.joinToString("'")
                val rawPenalty = count.toDouble() * count * (4.62 + 0.15 * (path.featureEdits - 1))
                val matched = spell(parts, boostUser = true).take(3)
                for (row in matched) {
                    items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - rawPenalty, preedit, false, used)
                }
                if (parts.size >= 2 && (matched.maxOfOrNull { it.freq } ?: 0) < 5_000) {
                    for (piece in cover(parts).take(1)) {
                        if (piece.text.isNotEmpty()) {
                            items += Scored(piece.text, piece.syllables, piece.freq, piece.score - rawPenalty, preedit, false, used, piece.pieces)
                        }
                    }
                }
            }
            return rank(items)
        }

        fun hasMultiAbbrevInitials(letters: String, wholeAbbrev: List<Scored>): Boolean {
            if (wholeAbbrev.isEmpty()) return false
            return tokenPaths(letters).any { path ->
                path.count { part -> part.length == 1 && part[0] !in "aeiouv" } >= 2
            }
        }

        private fun userBigramTransition(prevText: String, nextText: String): Double {
            if (prevText.isEmpty() || nextText.isEmpty() || userBigrams.isEmpty()) return 0.0
            var best = 0.0
            val maxLen = minOf(2, prevText.length)
            for (len in maxLen downTo 1) {
                val bucket = userBigrams[prevText.takeLast(len)] ?: continue
                val count = bucket[nextText] ?: continue
                if (count > 0) {
                    val bonus = 2.6 + 1.1 * ln((count + 1).toDouble())
                    if (bonus > best) best = bonus
                }
            }
            return best
        }

        fun applyGrammar(items: List<Scored>): List<Scored> {
            if (items.size < 2) return items
            val maxConsumed = items.maxOfOrNull { it.consumed } ?: return items
            var changed = false
            val rescored = items.mapIndexed { idx, item ->
                if (idx >= 40 || item.typo || item.consumed < maxConsumed || item.text.length < 3) {
                    item
                } else {
                    val gram = ChineseLM.grammarScore(item.text)
                    if (gram == 0.0) {
                        item
                    } else {
                        changed = true
                        PinyinScoring.adjustLinear(item, gram)
                    }
                }
            }
            return if (changed) rank(rescored) else items
        }

        fun applyContext(items: List<Scored>, cjkContext: String): List<Scored> {
            val maxConsumed = items.maxOfOrNull { it.consumed } ?: return items
            val suffixLengths = (1..minOf(3, cjkContext.length)).toList()
            val checkWindow = items.take(24)
            val compoundQueries = ArrayList<String>(checkWindow.size * suffixLengths.size * 2)
            for (cand in checkWindow) {
                if (cand.consumed < maxConsumed || cand.text.isEmpty()) continue
                val target = if (cand.text.length <= 4) cand.text else cand.text.take(2)
                for (len in suffixLengths) {
                    compoundQueries += cjkContext.takeLast(len) + target
                }
            }
            val compoundFreqs = if (compoundQueries.isEmpty()) emptyMap() else lexicon.phraseFreqs(compoundQueries)
            val reduplicatedAdverb = cjkContext.length >= 2 && cjkContext.last() == cjkContext[cjkContext.length - 2]

            val rescored = items.mapIndexed { idx, item ->
                if (idx >= 24 || item.consumed < maxConsumed) return@mapIndexed item
                val k = PinyinScoring.syllableCount(item).coerceAtLeast(1)
                val kScale = (k.toDouble() * k) / maxOf(1.0, k * 0.85)
                var bonus = 0.0
                for (len in minOf(4, cjkContext.length) downTo 1) {
                    val count = userBigrams[cjkContext.takeLast(len)]?.get(item.text) ?: 0
                    if (count > 0) {
                        val uBonus = ((if (len >= 2) 24.0 else 16.0) + 6.0 * ln((count + 1).toDouble())) * k * k
                        if (uBonus > bonus) bonus = uBonus
                    }
                }
                if (item.text.isNotEmpty() && item.text != "的" && item.text != "地" && item.text != "得") {
                    val target = if (item.text.length <= 4) item.text else item.text.take(2)
                    val longScale = if (item.text.length <= 4) 1.0 else 0.45
                    for (len in suffixLengths) {
                        val freq = compoundFreqs[cjkContext.takeLast(len) + target] ?: 0
                        if (freq >= 100) {
                            val cBonus = if (len >= 2) {
                                2.8 * ln(freq.toDouble()) * kScale * longScale
                            } else if (freq >= 500) {
                                minOf(14.0, 1.25 * ln(freq.toDouble())) * kScale * longScale
                            } else {
                                0.0
                            }
                            if (cBonus > bonus) bonus = cBonus
                        }
                    }
                }
                if (reduplicatedAdverb && item.text == "地" && item.syllables == "de") {
                    bonus = maxOf(bonus, 18.0)
                }
                val chineseBonus = ChineseLM.contextBonus(cjkContext, item.text, ngram, lm, gramLm)
                if (chineseBonus > 0.0) {
                    bonus = maxOf(bonus, chineseBonus * k * k)
                }
                if (bonus > 0.0) item.copy(score = item.score + bonus) else item
            }
            return rank(rescored)
        }

        fun typos(
            letters: String,
            touchHints: List<String> = emptyList(),
            touchSamples: List<TouchSample?> = emptyList(),
        ): List<Scored> {
            val items = ArrayList<Scored>()
            val corrected = correctedSegments(letters, trie, syllableList, touchHints, touchSamples, checkCurrent)
            for ((seg, cost, spatialPenalty) in corrected) {
                val k = seg.parts.size.coerceAtLeast(1)
                val perSylPen = if (cost == 1) {
                    if (spatialPenalty <= 0.35f) {
                        0.55 + 0.8 * spatialPenalty.coerceIn(0f, 1f)
                    } else if (spatialPenalty < 0.99f) {
                        2.15 - 1.05 * (1.0 - spatialPenalty.coerceIn(0f, 1f))
                    } else {
                        4.2
                    }
                } else {
                    3.20 * cost
                }
                val scaleK2 = if (k == 1) 4.0 else k.toDouble() * k
                val rawPenalty = if (cost == 1 && k >= 2) {
                    k * perSylPen * 1.6
                } else {
                    scaleK2 * perSylPen
                }
                val directRows = spell(seg.parts, boostUser = true).take(2)
                for (row in directRows) {
                    items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - rawPenalty, letters, true, letters.length)
                }
                if (seg.parts.size >= 2 && (directRows.maxOfOrNull { it.freq } ?: 0) < 5_000) {
                    for (piece in cover(seg.parts).take(1)) {
                        if (piece.text.isNotEmpty()) {
                            items += Scored(piece.text, piece.syllables, piece.freq, piece.score - rawPenalty, letters, true, letters.length, piece.pieces)
                        }
                    }
                }
            }
            // Cross-syllable adjacent transposition
            if (letters.length in 3..18) {
                for (idx in 0 until letters.length - 1) {
                    if (letters[idx] == letters[idx + 1]) continue
                    val chars = letters.toCharArray()
                    val tmp = chars[idx]
                    chars[idx] = chars[idx + 1]
                    chars[idx + 1] = tmp
                    val swapped = String(chars)
                    val seg = segmentChunk(swapped, trie, allowPartial = false)
                        .firstOrNull { !it.partial && it.parts.size >= 2 && it.parts.all { p -> p.length >= 2 } }
                        ?: continue
                    val k = seg.parts.size.coerceAtLeast(1)
                    val rawSwapPen = k.toDouble() * k * 1.4
                    val direct = spell(seg.parts, boostUser = true).take(2)
                    for (row in direct) {
                        items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - rawSwapPen, letters, true, letters.length)
                    }
                    if ((direct.maxOfOrNull { it.freq } ?: 0) < 5_000) {
                        for (piece in cover(seg.parts).take(1)) {
                            if (piece.text.isNotEmpty()) {
                                items += Scored(piece.text, piece.syllables, piece.freq, piece.score - rawSwapPen, letters, true, letters.length, piece.pieces)
                            }
                        }
                    }
                }
            }
            // 1-typo head + 1..2 char partial syllable tail
            if (letters.length >= 4) {
                for (tailLen in 1..minOf(2, letters.length - 2)) {
                    val headText = letters.dropLast(tailLen)
                    val tailText = letters.takeLast(tailLen)
                    val tailChars = charsOf(tailText)
                    if (tailChars.isEmpty()) continue
                    for ((seg, cost, headSpatial) in correctedSegments(
                        headText,
                        trie,
                        syllableList,
                        touchHints.take(headText.length),
                        touchSamples.take(headText.length),
                        checkCurrent,
                    ).filter { it.second == 1 }.take(2)) {
                        val hSyls = seg.parts.size.coerceAtLeast(1)
                        val headPieces = spell(seg.parts, boostUser = true).take(1).map {
                            Piece(it.text, it.syllables, it.freq, PinyinScoring.wordScore(it.text, it.freq))
                        }.ifEmpty { cover(seg.parts).take(1) }
                        for (hp in headPieces) {
                            for (tc in tailChars.take(2)) {
                                val totalK = hSyls + 1
                                val baseCombined = PinyinScoring.combinePiecesScore(
                                    hp.score,
                                    hSyls,
                                    hp.pieces,
                                    PinyinScoring.wordScore(tc.text, tc.freq),
                                    1,
                                    1,
                                    stepPen = 8.5,
                                )
                                val editUnit = if (headSpatial < 0.99f) 3.2 else 6.2
                                val rawPen = totalK.toDouble() * totalK * (editUnit * cost + 1.2)
                                items += Scored(
                                    hp.text + tc.text,
                                    joinSyl(hp.syllables, tc.syllables),
                                    minOf(hp.freq.coerceAtLeast(1), tc.freq),
                                    baseCombined - rawPen,
                                    letters,
                                    true,
                                    letters.length,
                                    hp.pieces + 1,
                                )
                            }
                        }
                    }
                    if (items.isNotEmpty()) break
                }
            }
            return rank(items)
        }

        fun weakStructuralRepairs(
            letters: String,
            minFreq: Int,
            terminalFallback: Boolean = false,
        ): List<Scored> {
            val duplicate = interiorDuplicateRepairs(letters, minFreq)
            if (duplicate.isNotEmpty()) return duplicate

            val swaps = boundarySwapRepairs(letters, minFreq)
            if (swaps.isNotEmpty()) return swaps

            return boundaryInitialRepairs(letters, minFreq, terminalFallback)
        }

        private fun boundaryInitialRepairs(
            letters: String,
            minFreq: Int,
            terminalFallback: Boolean,
        ): List<Scored> {
            if (letters.length !in 4..18) return emptyList()
            val lattice = buildLattice(letters, trie)
            val eligiblePositions = (2..letters.lastIndex)
                .filter { index ->
                    lattice[index].any { path -> path.parts.isNotEmpty() && path.parts.all { it.length >= 2 } } &&
                        canAddInitialAt(letters, index, trie)
                }
            val terminalPositions = eligiblePositions.filter { it == letters.lastIndex }
            val regularPositions = eligiblePositions.filter { it != letters.lastIndex }
            val positions = if (terminalFallback && terminalPositions.isNotEmpty()) {
                regularPositions.take(5)
            } else {
                regularPositions.take(6)
            }
            if (positions.isEmpty() && (!terminalFallback || terminalPositions.isEmpty())) return emptyList()

            val items = ArrayList<Scored>()
            val seen = HashSet<String>()
            for (pos in positions) {
                addInitialInsertionsAt(letters, pos, minFreq, seen, items)
            }
            if (items.isEmpty() && terminalFallback) {
                for (pos in terminalPositions) {
                    addInitialInsertionsAt(letters, pos, minFreq, seen, items)
                }
            }
            return rank(items).take(4)
        }

        /**
         * Enumerates consonant initials directly at a syllable boundary and queries [Lexicon.exact]
         * only for candidates that form a clean full-syllable path (no 64-row prefix truncation).
         */
        private fun addInitialInsertionsAt(
            letters: String,
            pos: Int,
            minFreq: Int,
            seen: MutableSet<String>,
            items: MutableList<Scored>,
        ) {
            checkCurrent()
            val prefix = letters.substring(0, pos)
            val suffix = letters.substring(pos)
            for (initial in CONSONANT_INITIALS) {
                val candidate = prefix + initial + suffix
                if (!hasCleanSyllablePath(candidate, trie)) continue
                for (row in filterBlocked(lexicon.exact(candidate, 4))) {
                    if (row.freq < minFreq || !seen.add(row.text)) continue
                    val parts = row.syllables.split(' ')
                    if (parts.size !in 2..6 || parts.any { it.length < 2 }) continue
                    if (parts.joinToString("") != row.letters) continue

                    var syllableStart = 0
                    var startsInsertedSyllable = false
                    for (part in parts) {
                        if (syllableStart == pos) {
                            startsInsertedSyllable = true
                            break
                        }
                        syllableStart += part.length
                    }
                    if (!startsInsertedSyllable) continue

                    val count = row.text.codePointCount(0, row.text.length)
                    if (count !in 2..6) continue
                    val rawPenalty = parts.size * 3.6
                    items += scored(
                        row,
                        PinyinScoring.wordScore(row.text, row.freq) - rawPenalty,
                        letters,
                        true,
                        letters.length,
                    )
                }
            }
        }

        /** Prunes single-letter insertions using [SylTrie] syllable paths before querying the lexicon. */
        fun insertionRepairs(letters: String, minFreq: Int = 10_000): List<Scored> {
            if (letters.length !in 3..18) return emptyList()
            val items = ArrayList<Scored>()
            val seen = HashSet<String>()
            val checked = HashSet<String>()
            for (pos in 0..letters.length) {
                for (ch in 'a'..'z') {
                    if (pos in 1 until letters.length && letters[pos - 1] == ch) continue
                    val candidate = letters.substring(0, pos) + ch + letters.substring(pos)
                    if (!checked.add(candidate)) continue
                    if (!hasAnyFullSyllablePath(candidate, trie)) continue
                    checkCurrent()
                    for (row in filterBlocked(lexicon.exact(candidate, 3))) {
                        if (row.freq < minFreq) continue
                        val count = row.text.codePointCount(0, row.text.length)
                        if (count !in 2..6 || !seen.add(row.text)) continue
                        val k = row.syllables.count { it == ' ' } + 1
                        val rawPenalty = k * 3.6
                        items += scored(
                            row,
                            PinyinScoring.wordScore(row.text, row.freq) - rawPenalty,
                            letters,
                            true,
                            letters.length,
                        )
                    }
                }
            }
            return rank(items).take(6)
        }

        private fun boundarySwapRepairs(letters: String, minFreq: Int): List<Scored> {
            if (letters.length !in 4..18) return emptyList()
            val items = ArrayList<Scored>()
            val seen = HashSet<String>()
            for (index in 0 until letters.lastIndex) {
                if (letters[index] == letters[index + 1]) continue
                val chars = letters.toCharArray()
                val tmp = chars[index]
                chars[index] = chars[index + 1]
                chars[index + 1] = tmp
                val candidate = String(chars)
                if (!seen.add(candidate) || !hasCleanSyllablePath(candidate, trie)) continue

                for (row in filterBlocked(lexicon.exact(candidate, 2))) {
                    if (row.freq < minFreq) continue
                    val count = row.text.codePointCount(0, row.text.length)
                    val parts = row.syllables.split(' ')
                    if (count !in 2..6 || parts.size !in 2..6 || parts.any { it.length < 2 }) continue
                    if (parts.joinToString("") != row.letters) continue
                    val rawPenalty = parts.size * 2.8
                    items += scored(
                        row,
                        PinyinScoring.wordScore(row.text, row.freq) - rawPenalty,
                        letters,
                        true,
                        letters.length,
                    )
                }
            }
            return rank(items).take(4)
        }

        fun doubleLeadRepairs(letters: String, minFreq: Int): List<Scored> {
            if (letters.length !in 3..18 || letters[0] != letters[1] || letters[0] in "aeiouv") return emptyList()
            val items = ArrayList<Scored>(4)
            for (row in filterBlocked(lexicon.exact(letters.drop(1), 6))) {
                if (row.freq < minFreq) continue
                val count = row.text.codePointCount(0, row.text.length)
                if (count !in 2..6) continue
                val k = row.syllables.count { it == ' ' } + 1
                items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - k * 4.0, letters, true, letters.length)
            }
            return rank(items).take(2)
        }

        fun interiorDuplicateRepairs(letters: String, minFreq: Int): List<Scored> {
            if (letters.length !in 4..18) return emptyList()
            val items = ArrayList<Scored>(6)
            val seen = HashSet<String>()
            for (index in 1 until letters.length - 1) {
                if (letters[index] != letters[index + 1]) continue
                val candidate = letters.removeRange(index, index + 1)
                for (row in filterBlocked(lexicon.exact(candidate, 6))) {
                    if (row.freq < minFreq) continue
                    val count = row.text.codePointCount(0, row.text.length)
                    if (count !in 2..6 || !seen.add(row.text)) continue
                    val k = row.syllables.count { it == ' ' } + 1
                    items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - k * 4.0, letters, true, letters.length)
                }
            }
            return rank(items).take(2)
        }

        fun softTouchVariants(letters: String, samples: List<TouchSample?>): List<Scored> {
            if (letters.length < 2) return emptyList()
            data class PosAlt(val pos: Int, val ch: Char, val penalty: Float)
            val collected = ArrayList<PosAlt>()
            val limit = minOf(letters.length, samples.size)
            for (pos in 0 until limit) {
                val sample = samples[pos] ?: continue
                val ch = letters[pos]
                val ambiguous = (sample.primary == ch) || ((sample.penaltyOf(ch) ?: 1f) >= 0.55f)
                if (!ambiguous) continue
                sample.alternatives
                    .filter { it.penalty <= 0.45f && it.ch in 'a'..'z' && it.ch != ch }
                    .sortedBy { it.penalty }
                    .take(2)
                    .forEach { alt -> collected += PosAlt(pos, alt.ch, alt.penalty) }
            }
            if (collected.isEmpty()) return emptyList()
            collected.sortBy { it.penalty }

            val variants = ArrayList<Pair<String, Double>>(8)
            for (pa in collected.take(6)) {
                val chars = letters.toCharArray()
                chars[pa.pos] = pa.ch
                variants += String(chars) to (0.75 + 4.20 * pa.penalty)
            }
            val distinctPos = collected.distinctBy { it.pos }
            if (distinctPos.size >= 2 && distinctPos[0].penalty <= 0.30f && distinctPos[1].penalty <= 0.30f) {
                val chars = letters.toCharArray()
                chars[distinctPos[0].pos] = distinctPos[0].ch
                chars[distinctPos[1].pos] = distinctPos[1].ch
                variants += String(chars) to (1.40 + 4.00 * (distinctPos[0].penalty + distinctPos[1].penalty))
            }

            val items = ArrayList<Scored>()
            for ((variant, perSylPen) in variants) {
                val vSegs = segmentPinyin(variant, trie)
                val vFull = vSegs.filter { !it.partial }
                val vOpen = vSegs.filter { seg ->
                    seg.partial && seg.parts.isNotEmpty() &&
                        (!trie.isWord(seg.parts.last()) || (seg.parts.last().length == 1 && trie.hasExtension(seg.parts.last())))
                }
                val vMinSyl = vFull
                    .filter { !shattersIncompleteTail(it.parts, trie) }
                    .minOfOrNull { it.parts.size }
                    ?: if (vOpen.isEmpty()) variant.length.coerceAtLeast(1) else Int.MAX_VALUE
                val vBook = Book(vMinSyl, variant.length, false, checkCurrent, cjkContext = cjkContext, blockedWords = blockedWords)
                for (seg in (vFull.take(2) + vOpen.take(1)).take(2)) {
                    for (cand in vBook.candidates(seg).take(4)) {
                        val k = PinyinScoring.syllableCount(cand).coerceAtLeast(1)
                        val extraSplits = if (vMinSyl < Int.MAX_VALUE && k > vMinSyl) k - vMinSyl else 0
                        val rawPen = k.toDouble() * k * (perSylPen + PinyinScoring.SPLIT_PENALTY * extraSplits)
                        items += cand.copy(score = cand.score - rawPen, shatteredTail = false)
                    }
                    for (pref in vBook.prefixes(seg).take(2)) {
                        val k = PinyinScoring.syllableCount(pref).coerceAtLeast(1)
                        items += pref.copy(score = pref.score - k.toDouble() * k * perSylPen)
                    }
                }
            }
            return rank(items)
        }

        fun anchor(seg: Seg?): List<Scored> {
            if (seg == null || seg.parts.isEmpty()) return emptyList()
            val syllable = seg.parts.first()
            val rows = if (seg.partial && seg.parts.size == 1) {
                charsOf(syllable)
            } else {
                spell(listOf(syllable), boostUser = true, limit = PinyinScoring.SINGLE_SYLLABLE_LIMIT)
                    .filter { it.text.codePointCount(0, it.text.length) == 1 }
                    .take(PinyinScoring.SINGLE_SYLLABLE_LIMIT)
                    .ifEmpty { charsOf(syllable) }
            }
            return rows.map { scored(it, PinyinScoring.wordScore(it.text, it.freq), syllable, false, syllable.length) }
        }

        fun firstLetterAnchor(letters: String): List<Scored> {
            for (index in letters.indices) {
                val ch = letters[index].toString()
                val rows = charsOf(ch)
                if (rows.isNotEmpty()) {
                    val consumed = index + 1
                    return rows.map {
                        scored(it, PinyinScoring.wordScore(it.text, it.freq) - 20.0, letters.substring(0, consumed), false, consumed)
                    }
                }
            }
            return emptyList()
        }

        private val exactRowFreq: Map<String, Int> by lazy {
            if (typedLetters.isEmpty()) {
                emptyMap()
            } else {
                val out = HashMap<String, Int>()
                for (row in filterBlocked(lexicon.exact(typedLetters, 24))) {
                    val previous = out[row.text] ?: 0
                    if (row.freq > previous) out[row.text] = row.freq
                }
                out
            }
        }

        private fun exactFreqOf(item: Scored): Int = exactRowFreq[item.text] ?: item.freq

        fun isExactWholeWord(item: Scored, letters: String): Boolean {
            if (item.typo || item.opened || item.shatteredTail) return false
            if (item.consumed != letters.length) return false
            if (item.syllables.isBlank()) return false
            if (item.syllables.replace(" ", "") != letters) return false
            if (item.preedit.filter { it in 'a'..'z' } != letters) return false
            return exactRowFreq.containsKey(item.text)
        }

        private fun isVariantReading(item: Scored): Boolean {
            if (item.syllables.isBlank()) return false
            val typedParts = item.preedit.split('\'').filter { it.isNotEmpty() }
            val rowParts = item.syllables.split(' ').filter { it.isNotEmpty() }
            if (typedParts.isEmpty() || typedParts.size != rowParts.size) return false
            for (index in typedParts.indices) {
                val typed = typedParts[index]
                val row = rowParts[index]
                if (typed != row && typed to row in PinyinScoring.fuzzySyllablePairs) return true
            }
            return false
        }

        private fun isUmlautReading(item: Scored): Boolean {
            if (item.syllables.isBlank()) return false
            val typedParts = item.preedit.split('\'').filter { it.isNotEmpty() }
            val rowParts = item.syllables.split(' ').filter { it.isNotEmpty() }
            if (typedParts.isEmpty() || typedParts.size != rowParts.size) return false
            var changed = false
            for (index in typedParts.indices) {
                val typed = typedParts[index]
                val row = rowParts[index]
                if (typed == row) continue
                if (typed to row !in PinyinScoring.umlautSyllablePairs) return false
                changed = true
            }
            return changed
        }

        private fun demoteBelowExact(
            item: Scored,
            exact: Scored,
            letters: String,
            protectRepairs: Boolean,
            allowGuesses: Boolean,
        ): Boolean {
            if (item.text == exact.text) return false
            if (isExactWholeWord(item, letters)) return false
            val rowLetters = item.syllables.replace(" ", "")
            if (item.syllables.isNotBlank() && rowLetters == letters) {
                return item.pieces >= 2 || item.syllables != exact.syllables
            }
            if (protectRepairs) return false
            if (isVariantReading(item)) return true
            if (!allowGuesses) return false
            if (isUmlautReading(item)) return false
            return item.freq < exactFreqOf(exact) * PinyinScoring.EXACT_DOMINANCE_RATIO
        }

        fun applyExactDominance(items: List<Scored>, letters: String, protectRepairs: Boolean = false): List<Scored> {
            if (items.size < 2) return items
            val exactIndex = items.indexOfFirst { isExactWholeWord(it, letters) }
            if (exactIndex <= 0) return items
            val exact = items[exactIndex]
            val rowFreq = exactFreqOf(exact)
            if (rowFreq < PinyinScoring.EXACT_ROW_MIN_FREQ) return items
            val allowGuesses = rowFreq >= PinyinScoring.EXACT_MIN_FREQ
            val ahead = items.subList(0, exactIndex)
            val demoted = ahead.filter { demoteBelowExact(it, exact, letters, protectRepairs, allowGuesses) }
            if (demoted.isEmpty()) return items
            val kept = ahead.filter { !demoteBelowExact(it, exact, letters, protectRepairs, allowGuesses) }
            val behind = items.subList(exactIndex + 1, items.size)
            return kept + listOf(exact) + demoted + behind
        }

        fun rank(items: List<Scored>): List<Scored> {
            checkCurrent()
            val best = LinkedHashMap<String, Scored>()
            for (item in items) {
                if (item.text.isEmpty()) continue
                val previous = best[item.text]
                if (previous == null || effective(item) > effective(previous)) best[item.text] = item
            }
            return best.values.sortedByDescending { effective(it) }
        }

        fun strongFuzzyRepair(items: List<Scored>, letters: String): Boolean =
            items.any { item -> isFuzzyRepair(item, letters) && item.freq >= 100_000 }

        fun hasExactReading(items: List<Scored>, letters: String): Boolean =
            items.any { isExactReading(it, letters) }

        fun promoteFuzzyRepair(items: List<Scored>, letters: String): List<Scored> {
            val ranked = rank(items)
            if (ranked.size < 3) return ranked
            val repair = ranked
                .filter { isPromotableFuzzy(it, letters) && it.pieces == 1 && it.freq >= 350_000 }
                .maxByOrNull { it.freq }
                ?: return ranked
            val index = ranked.indexOfFirst { it.text == repair.text }
            if (index in 0..2) return ranked
            val exactAhead = ranked.take(3).count { isExactReading(it, letters) }
            if (exactAhead == 0) return ranked
            val insertAt = maxOf(1, minOf(2, exactAhead))
            val displaced = ranked.getOrNull(insertAt) ?: return ranked
            if (repair.freq < displaced.freq * 3) return ranked
            val next = ranked.toMutableList()
            next.removeAt(index)
            next.add(insertAt, repair)
            return next
        }

        private fun isFuzzyRepair(item: Scored, letters: String): Boolean =
            !item.typo &&
                !item.opened &&
                item.consumed == letters.length &&
                item.preedit.filter { it in 'a'..'z' } != letters

        private fun isPromotableFuzzy(item: Scored, letters: String): Boolean {
            if (item.typo || item.consumed != letters.length) return false
            if (isFuzzyRepair(item, letters)) return true
            return item.opened && isFuzzySyllableExtension(item)
        }

        private fun isFuzzySyllableExtension(item: Scored): Boolean {
            val typed = item.preedit.split('\'').filter { it.isNotEmpty() }
            val actual = item.syllables.split(' ').filter { it.isNotEmpty() }
            if (typed.size != actual.size || typed.isEmpty()) return false
            var edits = 0
            for (index in typed.indices) {
                if (typed[index] == actual[index]) continue
                val expanded = expandSyllable(typed[index], fuzzyConfig)
                if (actual[index] !in expanded || actual[index] == typed[index]) return false
                edits++
            }
            return edits in 1..2
        }

        private fun isExactReading(item: Scored, letters: String): Boolean =
            !item.typo &&
                !item.opened &&
                item.consumed == letters.length &&
                item.preedit.filter { it in 'a'..'z' } == letters

        private fun continuationBonus(prefix: String, text: String): Double {
            if (prefix.isEmpty() || !text.startsWith(prefix)) return 0.0
            val rest = text.removePrefix(prefix)
            if (rest.isEmpty()) return 0.0
            val best = commonContinuations[prefix].orEmpty()
                .maxOfOrNull { hint ->
                    when {
                        rest.startsWith(hint) -> hint.length
                        hint.startsWith(rest) -> rest.length
                        else -> 0
                    }
                }
                ?: 0
            return if (best > 0) 1.8 + 0.4 * best else 0.0
        }

        private fun opened(seg: Seg): List<Scored> {
            val preedit = seg.parts.joinToString("'")
            val used = typedLength(seg.parts)
            val items = ArrayList<Scored>()
            val head = seg.parts.dropLast(1)
            val tail = normalizePrefix(seg.parts.last())
            val bareInitialTail = tail.length == 1 || tail in shengmu
            val canonicalHead = head.map { if (it == "r") "er" else (trie.canonicalOf(it) ?: it) }
            val normalizedParts = canonicalHead + tail
            val prefix = normalizedParts.joinToString(" ")
            val headText = if (canonicalHead.isEmpty()) {
                ""
            } else {
                spell(canonicalHead, boostUser = true).firstOrNull()?.text.orEmpty()
            }
            val longer = ArrayList<LexRow>(16)
            longer += filterBlocked(lexicon.spellingStarting(prefix, normalizedParts.size, 16))
            if (bareInitialTail && normalizedParts.size < 6) {
                longer += filterBlocked(lexicon.spellingStarting(prefix, normalizedParts.size + 1, 12))
            }
            longer += userRecords.filter { !isBlocked(it.text) && extends(baseUserRow(it), normalizedParts) }.map { baseUserRow(it) }
            for (row in longer) {
                if (!extends(row, normalizedParts)) continue
                val untyped = if (bareInitialTail) {
                    (row.syllables.split(' ').size - normalizedParts.size + 1).coerceAtLeast(1)
                } else {
                    (row.syllables.substringAfterLast(' ').length - tail.length).coerceAtLeast(1)
                }
                val rowSyllables = row.syllables.count { it == ' ' } + 1
                val collocation = continuationBonus(headText, row.text)
                items += scored(
                    row,
                    PinyinScoring.wordScore(row.text, row.freq) +
                        collocation * rowSyllables * rowSyllables,
                    preedit,
                    false,
                    used,
                    opened = true,
                    untyped = untyped,
                )
            }
            if (canonicalHead.isNotEmpty()) {
                for ((altHead, penPerSyl) in phoneticVariants(canonicalHead, allowSingle = true)) {
                    val altParts = altHead + tail
                    val altPrefix = altParts.joinToString(" ")
                    val count = altParts.size
                    val pen = count * count * penPerSyl
                    for (row in filterBlocked(lexicon.spellingStarting(altPrefix, altParts.size, 10))) {
                        if (!extends(row, altParts)) continue
                        val untyped = if (bareInitialTail) 1 else (row.syllables.substringAfterLast(' ').length - tail.length).coerceAtLeast(1)
                        items += scored(row, PinyinScoring.wordScore(row.text, row.freq) - pen, preedit, false, used, opened = true, untyped = untyped)
                    }
                }
            }
            // Trailing erhua support
            if (tail == "r" && canonicalHead.isNotEmpty()) {
                for (takeCount in 1..minOf(2, canonicalHead.size)) {
                    val erhuaParts = canonicalHead.takeLast(takeCount) + "er"
                    val erhuaRows = spell(erhuaParts, boostUser = true).take(2)
                    if (erhuaRows.isEmpty()) continue
                    val headLen = canonicalHead.size - takeCount
                    val erSyls = erhuaParts.size
                    val prefixHeads = headPieces(canonicalHead.dropLast(takeCount))
                    for (hp in prefixHeads) {
                        for (erRow in erhuaRows) {
                            val combined = hp.text + erRow.text
                            if (combined.isEmpty()) continue
                            val totalSyl = headLen + erSyls
                            val erhuaBonus = if (erRow.text.endsWith("儿")) 2.5 * totalSyl * totalSyl else 0.0
                            val combinedScore = PinyinScoring.combinePiecesScore(
                                hp.score,
                                headLen,
                                hp.pieces,
                                PinyinScoring.wordScore(erRow.text, erRow.freq),
                                erSyls,
                                1,
                            ) + erhuaBonus
                            items += Scored(
                                combined,
                                joinSyl(hp.syllables, erRow.syllables),
                                if (hp.text.isEmpty()) erRow.freq else minOf(hp.freq, erRow.freq),
                                combinedScore,
                                preedit,
                                false,
                                used,
                                hp.pieces + 1,
                            )
                        }
                    }
                }
            }
            val heads = headPieces(canonicalHead)
            val headSyls = canonicalHead.size
            for (piece in heads) {
                for (row in charsOf(tail)) {
                    val text = piece.text + row.text
                    if (text.isEmpty()) continue
                    val untyped = if (bareInitialTail) 1 else (row.syllables.length - tail.length).coerceAtLeast(1)
                    val clauseEndAdj = when {
                        headSyls >= 2 && row.text == "把" -> -1.8
                        headSyls >= 2 && tail.length == 1 && row.text in clauseFinalParticles -> 2.2
                        else -> 0.0
                    }
                    val combinedScore = PinyinScoring.combinePiecesScore(
                        piece.score,
                        headSyls,
                        piece.pieces,
                        PinyinScoring.wordScore(row.text, row.freq) + clauseEndAdj,
                        1,
                        1,
                        stepPen = 14.5,
                    )
                    items += Scored(
                        text,
                        joinSyl(piece.syllables, row.syllables),
                        if (piece.text.isEmpty()) row.freq else minOf(piece.freq, row.freq),
                        combinedScore,
                        preedit,
                        false,
                        used,
                        piece.pieces + 1,
                        opened = true,
                        untyped = untyped,
                    )
                }
            }
            return items
        }

        private fun headPieces(head: List<String>): List<Piece> {
            if (head.isEmpty()) return listOf(Piece("", "", 0, 0.0, pieces = 0))
            val words = spell(head, boostUser = true).take(3)
                .map { Piece(it.text, it.syllables, it.freq, PinyinScoring.wordScore(it.text, it.freq), pieces = 1) }
            val altWords = phoneticVariants(head, allowSingle = head.isNotEmpty()).flatMap { (alt, penPerSyl) ->
                val c = alt.size
                spell(alt, boostUser = true).take(2).map {
                    Piece(it.text, it.syllables, it.freq, PinyinScoring.wordScore(it.text, it.freq) - c * c * penPerSyl, pieces = 1)
                }
            }
            val built = if (head.size >= 2) cover(head) else emptyList()
            val merged = rankPieces(words + altWords + built).take(3)
            return merged.ifEmpty { listOf(Piece("", "", 0, 0.0, pieces = 0)) }
        }

        /**
         * Sentence DP with editor-context seeding at `dp[0]`, wider beam (`10`), and
         * per-span option expansion (`4`) so long sentences keep optimal paths alive.
         */
        private fun cover(parts: List<String>): List<Piece> {
            if (parts.isEmpty()) return emptyList()
            val dp = Array(parts.size + 1) { ArrayList<Piece>() }
            dp[0].add(Piece("", "", 0, 0.0, pieces = 0))
            val width = minOf(6, parts.size)
            val multiSylSentence = parts.size >= 2
            val hasContext = cjkContext.isNotEmpty()
            val contextSuffixes = if (hasContext) (1..minOf(2, cjkContext.length)).map { cjkContext.takeLast(it) } else emptyList()
            val contextPhraseCache = if (hasContext) HashMap<String, Int>() else null

            for (end in 1..parts.size) {
                val found = ArrayList<Piece>()
                for (start in maxOf(0, end - width) until end) {
                    if (parts.size >= 2 && start == 0 && end == parts.size) continue
                    if (dp[start].isEmpty()) continue
                    val spanLen = end - start
                    val subParts = parts.subList(start, end)
                    val spanOptions = ArrayList<Pair<LexRow, Double>>(10)
                    val spanLimit = when {
                        spanLen == 1 -> if (multiSylSentence) 10 else 6
                        spanLen == 2 -> 8
                        else -> 6
                    }
                    val spanTake = when {
                        spanLen == 1 -> if (multiSylSentence) 6 else 4
                        spanLen == 2 -> 6
                        else -> 4
                    }
                    for (row in spell(subParts, boostUser = (spanLen >= 2), limit = spanLimit).take(spanTake)) {
                        spanOptions += row to 0.0
                    }
                    if (spanLen >= 2) {
                        for ((altSub, penPerSyl) in phoneticVariants(subParts)) {
                            for (row in spell(altSub, boostUser = true).take(2)) {
                                spanOptions += row to (spanLen * penPerSyl)
                            }
                        }
                    } else if (multiSylSentence && (subParts[0] == "nu" || subParts[0] == "zhei" || subParts[0] == "nei")) {
                        for ((altSub, penPerSyl) in phoneticVariants(subParts, allowSingle = true)) {
                            for (row in spell(altSub, boostUser = false).take(1)) {
                                spanOptions += row to (penPerSyl + 1.1)
                            }
                        }
                    }
                    // Pre-fetch compound frequencies with editor context for start == 0 spans.
                    if (start == 0 && hasContext && spanOptions.isNotEmpty() && contextPhraseCache != null) {
                        val missing = ArrayList<String>()
                        for ((row, _) in spanOptions) {
                            if (row.text.length !in 1..3) continue
                            for (sfx in contextSuffixes) {
                                val q = sfx + row.text
                                if (q !in contextPhraseCache) missing += q
                            }
                        }
                        if (missing.isNotEmpty()) {
                            val fetched = lexicon.phraseFreqs(missing)
                            for (q in missing) contextPhraseCache[q] = fetched[q] ?: 0
                        }
                    }
                    val rowLmIds = if (!lm.isEmpty) {
                        IntArray(spanOptions.size) { i -> lmWordId(spanOptions[i].first.text) }
                    } else {
                        null
                    }
                    val transCache = if (spanLen >= 1 && !lm.isEmpty) HashMap<Long, Double>() else null
                    val lmSpanScale = (1.0 + 0.45 * (spanLen - 1)).coerceAtMost(2.0)
                    for (prev in dp[start]) {
                        var singleAddedForPrev = 0
                        for (optIdx in spanOptions.indices) {
                            val (row, variantPen) = spanOptions[optIdx]
                            val rowId = rowLmIds?.get(optIdx) ?: -1
                            if (spanLen == 1 && parts.size > 1) {
                                if (singleAddedForPrev >= 6) continue
                                singleAddedForPrev++
                            }
                            val stepPenalty = if (prev.pieces == 0) 0.0 else 5.5
                            val beforeParticle = start > 0 &&
                                end < parts.size &&
                                row.text in resultativeComplements &&
                                parts[end] in particleSyllables
                            val singleCharPen = when {
                                spanLen != 1 || parts.size <= 1 -> 0.0
                                start > 0 && row.text in grammaticalParticles -> 1.4
                                beforeParticle -> 2.0
                                else -> 5.2
                            }
                            val cohesion = 1.8 * (spanLen - 1) + if (spanLen >= 4) 7.5 * (spanLen - 2) else 0.0
                            val timeBonus = if (spanLen == 2 && isTemporalPrefix(prev.text) && isClockHourWord(row.text)) 5.5 else 0.0
                            val clauseEndAdj = if (end == parts.size && parts.size >= 3 && spanLen == 1 && row.text == "把") -1.5 else 0.0
                            val transitionBonus = if (prev.text.isEmpty()) {
                                if (!hasContext) {
                                    0.0
                                } else {
                                    var ctxBonus = (ChineseLM.contextBonus(cjkContext, row.text, ngram, lm, gramLm) +
                                        userBigramTransition(cjkContext, row.text)) * lmSpanScale
                                    if (contextPhraseCache != null && row.text.length in 1..3) {
                                        for (sfx in contextSuffixes) {
                                            val pf = contextPhraseCache[sfx + row.text] ?: 0
                                            if (pf >= 200) {
                                                val b = if (sfx.length >= 2) {
                                                    1.4 * ln(pf.toDouble())
                                                } else {
                                                    minOf(4.5, 0.45 * ln(pf.toDouble()))
                                                }
                                                if (b > ctxBonus) ctxBonus = b
                                            }
                                        }
                                    }
                                    ctxBonus
                                }
                            } else {
                                val baseCol = if (transCache != null && prev.lastWordId >= 0 && rowId >= 0) {
                                    val key = ((prev.prevWordId.toLong() + 1L) shl 40) or
                                        (prev.lastWordId.toLong() shl 20) or rowId.toLong()
                                    transCache[key] ?: ChineseLM.transitionBonusById(
                                        prev.prevWordId, prev.lastWordId, rowId,
                                        prev.lastWord, row.text, ngram, lm, fullPrevText = prev.text,
                                    ).also { transCache[key] = it }
                                } else {
                                    ChineseLM.transitionBonusById(
                                        prev.prevWordId, prev.lastWordId, rowId,
                                        prev.lastWord, row.text, ngram, lm, fullPrevText = prev.text,
                                    )
                                }
                                (baseCol + userBigramTransition(prev.text, row.text)) * lmSpanScale
                            }
                            val linearStep = spanLen * ln(row.freq.coerceAtLeast(1).toDouble()) +
                                cohesion + timeBonus + clauseEndAdj + transitionBonus -
                                singleCharPen - variantPen - stepPenalty
                            found += Piece(
                                prev.text + row.text,
                                joinSyl(prev.syllables, row.syllables),
                                if (prev.text.isEmpty()) row.freq else minOf(prev.freq, row.freq),
                                prev.score + linearStep,
                                prev.pieces + 1,
                                lastWord = row.text,
                                prevWord = prev.lastWord,
                                words = prev.words + row.text,
                                lastWordId = rowId,
                                prevWordId = prev.lastWordId,
                            )
                        }
                    }
                }
                // Bridge dead-end syllables so multi-word DP never collapses
                if (found.isEmpty() && dp[end - 1].isNotEmpty()) {
                    val bridgeRows = fallbackCharsForSyllable(parts[end - 1])
                    for (prev in dp[end - 1]) {
                        for (row in bridgeRows) {
                            val stepPenalty = if (prev.pieces == 0) 0.0 else 5.5
                            val transitionBonus = if (prev.text.isEmpty()) {
                                if (hasContext) ChineseLM.contextBonus(cjkContext, row.text, ngram, lm, gramLm) else 0.0
                            } else {
                                ChineseLM.transitionBonus(prev.prevWord, prev.lastWord, row.text, ngram, lm, fullPrevText = prev.text)
                            }
                            val linearStep = ln(row.freq.coerceAtLeast(1).toDouble()) - 6.0 + transitionBonus - stepPenalty
                            found += Piece(
                                prev.text + row.text,
                                joinSyl(prev.syllables, row.syllables),
                                if (prev.text.isEmpty()) row.freq else minOf(prev.freq, row.freq),
                                prev.score + linearStep,
                                prev.pieces + 1,
                                lastWord = row.text,
                                prevWord = prev.lastWord,
                                words = prev.words + row.text,
                            )
                        }
                    }
                }
                val bestLinear = LinkedHashMap<String, Piece>()
                for (cand in found) {
                    if (cand.text.isEmpty()) continue
                    val existing = bestLinear[cand.text]
                    if (existing == null || cand.score > existing.score) bestLinear[cand.text] = cand
                }
                dp[end] = ArrayList(bestLinear.values.sortedByDescending { it.score }.take(12))
            }
            val totalSyl = parts.size.coerceAtLeast(1)
            val coarse = dp[parts.size].take(12)
            val reranked = if (!gramLm.isEmpty && parts.size >= 2 && coarse.size > 1) {
                coarse.map { piece ->
                    val gramBonus = if (piece.words.isNotEmpty()) {
                        gramLm.scoreSentence(piece.words, cjkContext) * 1.15
                    } else {
                        0.0
                    }
                    if (gramBonus != 0.0) piece.copy(score = piece.score + gramBonus) else piece
                }.sortedByDescending { it.score }
            } else {
                coarse
            }
            return reranked.take(8).map { piece ->
                val mappedScore = if (totalSyl == 1) {
                    PinyinScoring.wordScore(piece.text, piece.freq)
                } else {
                    val avgPerSyl = piece.score / totalSyl.toDouble() - 2.8
                    totalSyl.toDouble() * totalSyl * avgPerSyl + PinyinScoring.FRAGMENT_PENALTY * (piece.pieces - 1).coerceAtLeast(0)
                }
                piece.copy(score = mappedScore)
            }
        }

        private fun phoneticVariants(parts: List<String>, allowSingle: Boolean = false): List<Pair<List<String>, Double>> {
            if (parts.isEmpty() || (!allowSingle && parts.size < 2)) return emptyList()
            val canonical = parts.map { if (it == "r") "er" else (trie.canonicalOf(it) ?: it) }
            val positions = ArrayList<Triple<Int, String, Double>>(2)
            for ((idx, syl) in canonical.withIndex()) {
                when (syl) {
                    "lu" -> positions += Triple(idx, "lv", 0.50)
                    "nu" -> positions += Triple(idx, "nv", 0.50)
                    "zhei" -> positions += Triple(idx, "zhe", 0.40)
                    "nei" -> positions += Triple(idx, "na", 0.40)
                }
                if (positions.size >= 2) break
            }
            if (positions.isEmpty()) return emptyList()
            val out = ArrayList<Pair<List<String>, Double>>(3)
            val totalMasks = 1 shl positions.size
            for (mask in 1 until totalMasks) {
                val copy = canonical.toMutableList()
                var totalPen = 0.0
                var subs = 0
                for (bit in positions.indices) {
                    if ((mask and (1 shl bit)) != 0) {
                        val (idx, replacement, pen) = positions[bit]
                        copy[idx] = replacement
                        totalPen += pen
                        subs++
                    }
                }
                out += copy to (totalPen / subs.coerceAtLeast(1))
            }
            return out
        }

        private fun isTemporalPrefix(text: String): Boolean {
            if (text.length < 2) return false
            return temporalSuffixes.any { text.endsWith(it) }
        }

        private fun isClockHourWord(text: String): Boolean =
            text.length == 2 && text[1] == '点' && text[0] in "一二两三四五六七八九十几"

        private fun fallbackCharsForSyllable(syllable: String): List<LexRow> {
            val normalized = normalizePrefix(syllable)
            when (normalized) {
                "n", "eng" -> {
                    val enRows = spell(listOf("en")).take(1)
                    if (enRows.isNotEmpty()) return enRows
                }
                "zhei" -> {
                    val zheRows = spell(listOf("zhe")).take(1)
                    if (zheRows.isNotEmpty()) return zheRows
                }
                "r" -> {
                    val erRows = spell(listOf("er")).take(1)
                    if (erRows.isNotEmpty()) return erRows
                }
            }
            val fromPhrases = lexicon.prefixed(normalized, 8).mapNotNull { row ->
                val sylParts = row.syllables.split(' ')
                if (sylParts.firstOrNull() == normalized && row.text.isNotEmpty()) {
                    val cp = row.text.codePointAt(0)
                    val firstChar = String(Character.toChars(cp))
                    LexRow(firstChar, normalized, normalized, row.freq)
                } else {
                    null
                }
            }.distinctBy { it.text }.take(2)
            if (fromPhrases.isNotEmpty()) return fromPhrases

            for (len in normalized.length downTo 1) {
                val found = charsOf(normalized.substring(0, len))
                if (found.isNotEmpty()) return found.take(2)
            }
            return emptyList()
        }

        private fun spell(parts: List<String>, boostUser: Boolean = false, limit: Int = 12): List<LexRow> {
            checkCurrent()
            if (parts.isEmpty()) return emptyList()
            val canonicalParts = parts.map { if (it == "r") "er" else (trie.canonicalOf(it) ?: it) }
            val key = canonicalParts.joinToString(" ")
            val cacheKey = "${if (boostUser) "u" else "d"}:$limit:$key"
            return cache.getOrPut(cacheKey) {
                val rawDict = lexicon.spelling(key, limit).ifEmpty {
                    if (canonicalParts.size == 1) {
                        lexicon.charsStarting(key, limit).filter { it.syllables == key && it.text.length == 1 }
                    } else {
                        emptyList()
                    }
                }
                val dict = filterBlocked(rawDict)
                if (!boostUser && dict.isNotEmpty()) {
                    dict
                } else {
                    val extra = userRecords.filter { !isBlocked(it.text) && it.syllables == key }.map { baseUserRow(it) }
                    mergeUserRows(dict, extra)
                }
            }
        }

        private fun charsOf(prefix: String): List<LexRow> {
            checkCurrent()
            val normalized = normalizePrefix(prefix)
            if (normalized.isEmpty()) return emptyList()
            val fromDict = lexicon.charsStarting(normalized, 10)
                .filter { it.text.length == 1 && it.syllables.startsWith(normalized) }
            val fromUser = userRecords.asSequence()
                .filter { it.text.length == 1 && it.syllables.indexOf(' ') < 0 && it.syllables.startsWith(normalized) }
                .map { baseUserRow(it) }
                .toList()
            return mergeUserRows(fromDict, fromUser)
                .distinctBy { it.text }
                .sortedByDescending { rowOrder(it) }
                .take(6)
        }

        private fun normalizePrefix(prefix: String): String = when {
            prefix == "jv" -> "ju"
            prefix == "qv" -> "qu"
            prefix == "xv" -> "xu"
            prefix == "yv" -> "yu"
            prefix == "nue" && trie.canonicalOf("nue") != null -> trie.canonicalOf("nue")!!
            prefix == "lue" && trie.canonicalOf("lue") != null -> trie.canonicalOf("lue")!!
            else -> trie.canonicalOf(prefix) ?: prefix
        }

        private fun tokenPaths(text: String): List<List<String>> = listOf(
            tokens(text, mergeShengmu = true, splitTrailingNg = false),
            tokens(text, mergeShengmu = false, splitTrailingNg = false),
            tokens(text, mergeShengmu = true, splitTrailingNg = true),
        ).distinct()

        private fun tokens(text: String, mergeShengmu: Boolean, splitTrailingNg: Boolean = false): List<String> {
            val out = ArrayList<String>()
            var index = 0
            while (index < text.length) {
                var end = -1
                var canonicalMatch: String? = null
                for ((cut, canonical) in trie.canonicalEndings(text, index)) {
                    if (cut - index >= 2 && cut > end) {
                        end = cut
                        canonicalMatch = canonical
                    }
                }
                if (
                    splitTrailingNg &&
                    canonicalMatch != null &&
                    canonicalMatch.endsWith("ng") &&
                    end < text.length &&
                    text[end] !in "aeiouv"
                ) {
                    val shorterEnd = end - 1
                    val shorterSyl = trie.canonicalOf(text.substring(index, shorterEnd))
                    if (shorterSyl != null && shorterEnd - index >= 2) {
                        end = shorterEnd
                        canonicalMatch = shorterSyl
                    }
                }
                if (end > index && canonicalMatch != null) {
                    out += canonicalMatch
                    index = end
                    continue
                }
                if (mergeShengmu && index + 2 <= text.length && text.substring(index, index + 2) in shengmu) {
                    out += text.substring(index, index + 2)
                    index += 2
                    continue
                }
                out += text.substring(index, index + 1)
                index += 1
            }
            return out
        }

        private fun fits(parts: List<String>, token: List<String>): Boolean {
            for (index in token.indices) {
                val typed = token[index]
                val syllable = parts[index]
                val canonicalTyped = trie.canonicalOf(typed)
                if (typed.length >= 2 && canonicalTyped != null) {
                    if (syllable != canonicalTyped) return false
                } else {
                    val prefix = normalizePrefix(typed)
                    if (!syllable.startsWith(prefix)) return false
                }
            }
            return true
        }

        private fun extends(row: LexRow, parts: List<String>): Boolean {
            val syllables = row.syllables.split(' ')
            if (syllables.size < parts.size || parts.isEmpty()) return false
            for (index in 0 until parts.lastIndex) {
                val target = trie.canonicalOf(parts[index]) ?: parts[index]
                if (syllables[index] != target) return false
            }
            val typed = normalizePrefix(parts.last())
            val last = syllables[parts.lastIndex]
            if (!last.startsWith(typed) || last.length <= typed.length) return false
            return syllables.drop(parts.size).all { it.isNotEmpty() }
        }

        private fun scored(
            row: LexRow,
            score: Double,
            preedit: String,
            typo: Boolean,
            consumed: Int,
            pieces: Int = 1,
            opened: Boolean = false,
            untyped: Int = 0,
            shatteredTail: Boolean = false,
        ) = Scored(row.text, row.syllables, row.freq, score, preedit, typo, consumed, pieces, opened, untyped, shatteredTail)

        private fun typedLength(parts: List<String>) = parts.sumOf { it.length }

        private fun pieceEffective(item: Piece): Double =
            item.score - PinyinScoring.FRAGMENT_PENALTY * (item.pieces - 1).coerceAtLeast(0)

        private fun rankPieces(items: List<Piece>): List<Piece> {
            val best = LinkedHashMap<String, Piece>()
            for (item in items) {
                if (item.text.isEmpty()) continue
                val previous = best[item.text]
                if (previous == null || pieceEffective(item) > pieceEffective(previous)) best[item.text] = item
            }
            return best.values.sortedByDescending { pieceEffective(it) }
        }

        private fun joinSyl(left: String, right: String): String = when {
            left.isEmpty() -> right
            right.isEmpty() -> left
            else -> "$left $right"
        }
    }

    private companion object {
        val shengmu = setOf("zh", "ch", "sh")
        val grammaticalParticles = setOf("的", "了", "吗", "呢", "吧", "啊", "呀", "啦", "着", "过")
        val clauseFinalParticles = setOf("吧", "了", "吗", "呢", "啊", "呀", "啦")
        val resultativeComplements = setOf("到", "好", "完", "走", "来", "去", "给", "上", "下", "成", "住", "出")
        val particleSyllables = setOf("le", "de", "ma", "ba", "ne", "la", "guo", "zhe")
        val dayPrefixes = setOf("今天", "明天", "昨天", "后天", "每天", "今晚", "明早")
        val dayCollocations = setOf("早上", "上午", "下午", "晚上", "中午", "凌晨", "天气")
        val temporalSuffixes = listOf("早上", "上午", "下午", "晚上", "中午", "凌晨", "明早", "今晚")
        val commonContinuations = mapOf(
            "我" to listOf("们", "的", "是", "在", "有", "也", "觉得", "想"),
            "你" to listOf("们", "的", "好", "是", "在", "有"),
            "他" to listOf("们", "的", "是", "在"),
            "她" to listOf("们", "的", "是", "在"),
            "我们" to listOf("的", "是", "在", "都", "一起", "可以"),
            "你们" to listOf("的", "好", "是", "在"),
            "谢谢" to listOf("你", "大家", "啦"),
            "不好" to listOf("意思", "看"),
            "没有" to listOf("问题", "办法", "关系"),
            "没" to listOf("关系", "问题", "事", "有"),
            "可以" to listOf("的", "吗", "了"),
            "什么" to listOf("时候", "意思", "样"),
            "怎么" to listOf("样", "办", "回事"),
        )
    }
}
