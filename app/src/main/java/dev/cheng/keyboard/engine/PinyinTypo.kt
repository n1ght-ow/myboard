package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.TouchSample

internal data class Edge(val syllable: String, val end: Int, val cost: Int, val spatialPenalty: Float = 1f)

internal data class TypoNode(
    val parts: List<String>,
    val cost: Int,
    val score: Double,
    val spatialPenalty: Float,
    val editPos: Int = -1,
)

internal fun correctedSegments(
    text: String,
    trie: SylTrie,
    syllableList: List<String>,
    touchHints: List<String>,
    touchSamples: List<TouchSample?>,
    checkCurrent: () -> Unit,
): List<Triple<Seg, Int, Float>> {
    val paths = Array(text.length + 1) { ArrayList<TypoNode>(4) }
    paths[0].add(TypoNode(emptyList(), 0, 0.0, 1f, -1))
    for (start in 0 until text.length) {
        checkCurrent()
        val from = paths[start]
        if (from.isEmpty()) continue
        for (edge in syllableEdges(text, start, trie, syllableList, touchHints, touchSamples)) {
            val dest = paths[edge.end]
            val consumed = edge.end - start
            for (node in from) {
                val cost = node.cost + edge.cost
                if (cost > 2) continue
                val nextPenalty = if (edge.cost > 0) {
                    minOf(node.spatialPenalty, edge.spatialPenalty)
                } else {
                    node.spatialPenalty
                }
                val spatialBonus = if (edge.cost > 0) 6.0 * (1.0 - edge.spatialPenalty) else 0.0
                val nextEditPos = if (edge.cost > 0 && node.editPos < 0) start else node.editPos
                dest += TypoNode(
                    node.parts + edge.syllable,
                    cost,
                    node.score + consumed * consumed - edge.cost * 6.0 + spatialBonus,
                    nextPenalty,
                    nextEditPos,
                )
            }
            pruneTypoNodes(dest)
        }
    }
    val sortedFinal = paths[text.length]
        .filter { it.cost > 0 && it.parts.isNotEmpty() }
        .sortedWith(
            compareBy<TypoNode> { it.cost }
                .thenBy { it.spatialPenalty }
                .thenByDescending { it.score },
        )
    val finalPerPos = HashMap<Int, Int>()
    val diversified = ArrayList<Triple<Seg, Int, Float>>(36)
    val seenFinal = HashSet<Pair<List<String>, Int>>()
    for (node in sortedFinal) {
        val key = node.parts to node.cost
        if (!seenFinal.add(key)) continue
        val posCount = finalPerPos[node.editPos] ?: 0
        if (posCount >= 5) continue
        finalPerPos[node.editPos] = posCount + 1
        diversified += Triple(Seg(node.parts, partial = false), node.cost, node.spatialPenalty)
        if (diversified.size >= 36) break
    }
    return diversified
}

private fun syllableEdges(
    text: String,
    start: Int,
    trie: SylTrie,
    syllableList: List<String>,
    touchHints: List<String>,
    touchSamples: List<TouchSample?>,
): List<Edge> {
    val exact = trie.canonicalEndings(text, start).mapNotNull { (end, canonical) ->
        if (isFullLatticeSyllable(canonical)) Edge(canonical, end, 0) else null
    }
    val typos = ArrayList<Edge>()
    val remain = text.length - start
    for (syllable in syllableList) {
        if (syllable.length < 2 || syllable.length > remain + 1) continue
        val edge = typoEdge(text, start, syllable, touchHints, touchSamples) ?: continue
        typos += edge
    }
    typos.sortWith(
        compareBy<Edge> { it.cost }
            .thenBy { it.spatialPenalty }
            .thenByDescending { it.syllable.length },
    )
    return exact + typos.take(6)
}

private fun typoEdge(
    text: String,
    start: Int,
    syllable: String,
    touchHints: List<String>,
    touchSamples: List<TouchSample?>,
): Edge? {
    val remain = text.length - start
    var best: Edge? = null
    for (take in intArrayOf(syllable.length, syllable.length - 1, syllable.length + 1)) {
        if (take < 1 || take > remain) continue
        val sub = text.substring(start, start + take)
        if (take == syllable.length - 1 && start + take == text.length && syllable.startsWith(sub)) continue
        val (cost, spatialPenalty) = editCost(sub, syllable, touchHints, touchSamples, start) ?: continue
        if (cost != 1) continue
        val edge = Edge(syllable, start + take, cost, spatialPenalty)
        if (
            best == null ||
            edge.spatialPenalty < best.spatialPenalty ||
            (edge.spatialPenalty == best.spatialPenalty && take > best.end - start)
        ) {
            best = edge
        }
    }
    return best
}

private fun pruneTypoNodes(nodes: MutableList<TypoNode>) {
    if (nodes.size <= 24) return
    nodes.sortWith(compareBy<TypoNode> { it.cost }.thenBy { it.spatialPenalty }.thenByDescending { it.score })
    val kept = ArrayList<TypoNode>(42)
    var plain = 0
    var edited = 0
    val perEditPos = HashMap<Int, Int>()
    for (node in nodes) {
        if (node.cost == 0 && plain < 6) {
            kept += node
            plain++
        } else if (node.cost > 0 && edited < 36) {
            val posCount = perEditPos[node.editPos] ?: 0
            if (posCount < 5) {
                kept += node
                edited++
                perEditPos[node.editPos] = posCount + 1
            }
        }
    }
    nodes.clear()
    nodes.addAll(kept)
}

internal fun editCost(
    typed: String,
    target: String,
    touchHints: List<String> = emptyList(),
    touchSamples: List<TouchSample?> = emptyList(),
    offset: Int = 0,
): Pair<Int, Float>? {
    if (typed == target) return 0 to 1f
    val gap = typed.length - target.length
    if (gap > 1 || gap < -1) return null
    if (gap == 0) {
        var diff = -1
        for (i in typed.indices) {
            if (typed[i] == target[i]) continue
            if (diff < 0) {
                diff = i
            } else if (diff == i - 1 && typed[i] == target[diff] && typed[diff] == target[i]) {
                for (cursor in i + 1 until typed.length) {
                    if (typed[cursor] != target[cursor]) return null
                }
                return 1 to 1f
            } else {
                return null
            }
        }
        if (diff < 0) return 0 to 1f
        val sample = touchSamples.getOrNull(offset + diff)
        val samplePenalty = sample?.penaltyOf(target[diff])
        val legacyHit = sample == null && target[diff] in touchHints.getOrNull(offset + diff).orEmpty()
        val isNeighbor = adjacentKey(typed[diff], target[diff])
        val spatialPenalty = when {
            samplePenalty != null -> samplePenalty.coerceIn(0f, 1f)
            legacyHit -> 0.2f
            isNeighbor -> 0.55f
            else -> 1f
        }
        return if (samplePenalty != null || legacyHit || isNeighbor) {
            1 to spatialPenalty
        } else {
            null
        }
    }
    val longer = if (gap > 0) typed else target
    val shorter = if (gap > 0) target else typed
    var i = 0
    var j = 0
    var skipped = false
    while (i < longer.length && j < shorter.length) {
        if (longer[i] == shorter[j]) {
            i++
            j++
        } else if (!skipped) {
            skipped = true
            i++
        } else {
            return null
        }
    }
    if (j != shorter.length) return null
    val leftover = longer.length - i
    if (!skipped && leftover == 1) return 1 to 1f
    if (skipped && leftover == 0) return 1 to 1f
    return null
}

internal fun hasInformativeTouchCandidates(
    letters: String,
    touchHints: List<String>,
    touchSamples: List<TouchSample?>,
): Boolean {
    for (index in letters.indices) {
        val typed = letters[index]
        val legacyAlternative = touchHints.getOrNull(index).orEmpty()
            .any { it.lowercaseChar() in 'a'..'z' && it.lowercaseChar() != typed }
        if (legacyAlternative) return true

        val sampleAlternative = touchSamples.getOrNull(index)?.alternatives.orEmpty()
            .any { it.ch.lowercaseChar() in 'a'..'z' && it.ch.lowercaseChar() != typed }
        if (sampleAlternative) return true
    }
    return false
}

internal fun adjacentKey(left: Char, right: Char): Boolean {
    val neighbors = when (left) {
        'q' -> "wa"
        'w' -> "qase"
        'e' -> "wsdr"
        'r' -> "edft"
        't' -> "rfgy"
        'y' -> "tghu"
        'u' -> "yhji"
        'i' -> "ujko"
        'o' -> "iklp"
        'p' -> "ol"
        'a' -> "qwsz"
        's' -> "weadzx"
        'd' -> "ersfcx"
        'f' -> "rtgvcd"
        'g' -> "tyhbvf"
        'h' -> "yujnbg"
        'j' -> "uikmnh"
        'k' -> "iolmj"
        'l' -> "opk"
        'z' -> "asx"
        'x' -> "zsdc"
        'c' -> "xdfv"
        'v' -> "cfgb"
        'b' -> "vghn"
        'n' -> "bhjm"
        'm' -> "njk"
        else -> ""
    }
    return right in neighbors
}

internal const val CONSONANT_INITIALS = "bcdfghjklmnpqrstwxyz"

internal fun canAddInitialAt(text: String, pos: Int, trie: SylTrie): Boolean {
    for (initial in CONSONANT_INITIALS) {
        val maxEnd = minOf(text.length, pos + 6)
        for (end in (pos + 1)..maxEnd) {
            if (trie.canonicalOf(initial + text.substring(pos, end)) != null) return true
        }
    }
    return false
}
