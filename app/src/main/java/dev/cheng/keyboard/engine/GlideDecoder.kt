package dev.cheng.keyboard.engine

import dev.cheng.keyboard.ime.layout.PlacedKey
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.GlidePoint
import dev.cheng.keyboard.model.KeyKind
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

data class KeyCoord(val ch: Char, val x: Float, val y: Float)

fun letterCoordsOf(keys: List<PlacedKey>): Map<Char, KeyCoord> {
    val out = HashMap<Char, KeyCoord>(26)
    for (key in keys) {
        if (key.model.kind != KeyKind.Letter) continue
        val ch = key.model.label.firstOrNull()?.lowercaseChar()?.takeIf { it in 'a'..'z' } ?: continue
        out[ch] = KeyCoord(ch, key.x + key.w * 0.5f, key.y + key.h * 0.5f)
    }
    return out
}

fun resamplePath(points: List<GlidePoint>, n: Int = 24): List<Pair<Float, Float>> {
    if (points.isEmpty() || n <= 0) return emptyList()
    if (points.size == 1 || n == 1) {
        val p = points.first()
        return List(n) { p.x to p.y }
    }
    val raw = points.map { it.x to it.y }
    return resamplePolyline(raw, n)
}

internal fun resamplePolyline(pts: List<Pair<Float, Float>>, n: Int): List<Pair<Float, Float>> {
    if (pts.isEmpty() || n <= 0) return emptyList()
    if (pts.size == 1 || n == 1) return List(n) { pts.first() }
    val cum = FloatArray(pts.size)
    for (i in 1 until pts.size) {
        cum[i] = cum[i - 1] + hypot(pts[i].first - pts[i - 1].first, pts[i].second - pts[i - 1].second)
    }
    val total = cum.last()
    if (total <= 1e-4f) return List(n) { pts.first() }
    val out = ArrayList<Pair<Float, Float>>(n)
    var seg = 0
    for (i in 0 until n) {
        val target = total * i / (n - 1)
        while (seg < pts.size - 2 && cum[seg + 1] < target) seg++
        val segStart = cum[seg]
        val segLen = (cum[seg + 1] - segStart).coerceAtLeast(1e-4f)
        val t = ((target - segStart) / segLen).coerceIn(0f, 1f)
        val x = pts[seg].first + (pts[seg + 1].first - pts[seg].first) * t
        val y = pts[seg].second + (pts[seg + 1].second - pts[seg].second) * t
        out += x to y
    }
    return out
}

private fun normalizeShape(pts: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
    if (pts.isEmpty()) return emptyList()
    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var sumX = 0f
    var sumY = 0f
    for ((x, y) in pts) {
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
        sumX += x
        sumY += y
    }
    val meanX = sumX / pts.size
    val meanY = sumY / pts.size
    val scale = max(maxX - minX, maxY - minY).coerceAtLeast(1f)
    return pts.map { (x, y) -> ((x - meanX) / scale) to ((y - meanY) / scale) }
}

private fun estimateKeyPitch(coords: Map<Char, KeyCoord>): Float {
    val q = coords['q']
    val w = coords['w']
    if (q != null && w != null) {
        val d = hypot(w.x - q.x, w.y - q.y)
        if (d > 1f) return d
    }
    var minD = Float.POSITIVE_INFINITY
    val values = coords.values.toList()
    for (i in values.indices) {
        for (j in i + 1 until values.size) {
            val d = hypot(values[i].x - values[j].x, values[i].y - values[j].y)
            if (d > 1f && d < minD) minD = d
        }
    }
    return if (minD.isFinite()) minD else 80f
}

private fun nearestLetters(
    x: Float,
    y: Float,
    coords: Map<Char, KeyCoord>,
    count: Int,
    maxDist: Float,
): Set<Char> = coords.values
    .map { it.ch to hypot(it.x - x, it.y - y) }
    .filter { it.second <= maxDist }
    .sortedBy { it.second }
    .take(count)
    .map { it.first }
    .toSet()

private fun meanDistance(a: List<Pair<Float, Float>>, b: List<Pair<Float, Float>>): Float {
    val n = min(a.size, b.size)
    if (n == 0) return Float.POSITIVE_INFINITY
    var sum = 0f
    for (i in 0 until n) {
        sum += hypot(a[i].first - b[i].first, a[i].second - b[i].second)
    }
    return sum / n
}

private fun wordPolyline(word: String, coords: Map<Char, KeyCoord>): List<Pair<Float, Float>>? {
    val out = ArrayList<Pair<Float, Float>>(word.length)
    var prev: Char? = null
    for (ch in word) {
        if (ch == prev) continue
        val c = coords[ch] ?: return null
        out += c.x to c.y
        prev = ch
    }
    return if (out.size >= 2) out else null
}

fun decodeEnglishGlide(
    points: List<GlidePoint>,
    coords: Map<Char, KeyCoord>,
    vocab: List<Pair<String, Int>>,
    maxResults: Int = 6,
): List<Candidate> {
    if (points.size < 2 || coords.isEmpty() || vocab.isEmpty()) return emptyList()
    val pitch = estimateKeyPitch(coords)
    val start = points.first()
    val end = points.last()
    val startKeys = nearestLetters(start.x, start.y, coords, count = 3, maxDist = pitch * 1.45f)
    val endKeys = nearestLetters(end.x, end.y, coords, count = 3, maxDist = pitch * 1.45f)
    if (startKeys.isEmpty() || endKeys.isEmpty()) return emptyList()

    val n = 24
    val resampled = resamplePath(points, n)
    val userShape = normalizeShape(resampled)
    val scored = ArrayList<Pair<String, Pair<Int, Float>>>()

    for ((rawWord, freq) in vocab) {
        val word = rawWord.lowercase()
        if (word.length < 2) continue
        if (word.first() !in startKeys || word.last() !in endKeys) continue
        val idealPts = wordPolyline(word, coords) ?: continue
        val ideal = resamplePolyline(idealPts, n)
        val locDist = meanDistance(resampled, ideal) / pitch
        if (locDist > 1.8f) continue
        val shapeDist = meanDistance(userShape, normalizeShape(ideal))
        val freqBonus = 0.035f * ln(freq.coerceAtLeast(1).toFloat())
        val score = locDist + shapeDist * 1.15f - freqBonus
        scored += word to (freq to score)
    }

    return scored
        .sortedBy { it.second.second }
        .take(maxResults)
        .map { (word, meta) -> Candidate(word, word, meta.first) }
}

private data class SylBeam(
    val idx: Int,
    val syllables: List<String>,
    val score: Float,
)

fun decodePinyinGlide(
    points: List<GlidePoint>,
    coords: Map<Char, KeyCoord>,
    syllables: List<String>,
    lexiconBoost: (String) -> Boolean = { false },
    maxResults: Int = 4,
): List<String> {
    if (points.size < 2 || coords.isEmpty() || syllables.isEmpty()) return emptyList()
    val pitch = estimateKeyPitch(coords)
    val m = 24
    val path = resamplePath(points, m)
    val userShape = normalizeShape(path)

    val byStart = HashMap<Char, MutableList<String>>(26)
    for (s in syllables) {
        if (s.length < 2 || s.any { it !in 'a'..'z' }) continue
        byStart.getOrPut(s.first()) { ArrayList() } += s
    }

    val nearAt = Array(m) { idx ->
        nearestLetters(path[idx].first, path[idx].second, coords, count = 4, maxDist = pitch * 1.45f)
    }

    val idealCache = HashMap<String, List<Pair<Float, Float>>>()
    fun idealFor(syl: String): List<Pair<Float, Float>>? {
        idealCache[syl]?.let { return it }
        val poly = wordPolyline(syl, coords) ?: return null
        val sampled = resamplePolyline(poly, 8)
        idealCache[syl] = sampled
        return sampled
    }

    val beamWidth = 10
    val maxSyllables = 4
    var active = listOf(SylBeam(idx = 0, syllables = emptyList(), score = 0f))
    val finished = ArrayList<SylBeam>()

    // Direct single-syllable candidates matching path start and end
    val startSet = nearAt[0]
    val endSet = nearAt[m - 1]
    for (ch in startSet) {
        val cands = byStart[ch] ?: continue
        for (syl in cands) {
            if (syl.last() in endSet) {
                finished += SylBeam(m - 1, listOf(syl), 0f)
            }
        }
    }

    for (depth in 0 until maxSyllables) {
        val next = ArrayList<SylBeam>()
        for (beam in active) {
            if (beam.idx >= m - 1) {
                finished += beam
                continue
            }
            val startRange = if (depth == 0) 0..0 else beam.idx..(beam.idx + 7).coerceAtMost(m - 2)
            for (startIdx in startRange) {
                val startKeys = nearAt[startIdx]
                if (startKeys.isEmpty()) continue
                for (ch in startKeys) {
                    val cands = byStart[ch] ?: continue
                    for (syl in cands) {
                        val lastCh = syl.last()
                        val ideal = idealFor(syl) ?: continue
                        var bestEnd = -1
                        var bestSegCost = Float.POSITIVE_INFINITY
                        var endIdx = startIdx + 1
                        while (endIdx < m) {
                            if (lastCh in nearAt[endIdx]) {
                                val segPts = path.subList(startIdx, endIdx + 1)
                                val segSampled = resamplePolyline(segPts, ideal.size)
                                val dist = meanDistance(segSampled, ideal) / pitch
                                if (dist < bestSegCost) {
                                    bestSegCost = dist
                                    bestEnd = endIdx
                                }
                            }
                            endIdx++
                        }
                        if (bestEnd > startIdx && bestSegCost <= 1.35f) {
                            val bridgePenalty = if (depth == 0) 0f else (startIdx - beam.idx) * 0.03f
                            val nextScore = beam.score + bestSegCost + bridgePenalty + 0.10f
                            val nextBeam = SylBeam(bestEnd, beam.syllables + syl, nextScore)
                            if (bestEnd == m - 1) {
                                finished += nextBeam
                            } else {
                                next += nextBeam
                            }
                        }
                    }
                }
            }
        }
        if (next.isEmpty()) break
        active = next.sortedBy { it.score }.take(beamWidth)
    }

    val dedup = LinkedHashMap<String, Float>()
    for (beam in finished) {
        val combined = beam.syllables.joinToString("")
        if (combined in dedup) continue
        val idealPts = wordPolyline(combined, coords) ?: continue
        val ideal = resamplePolyline(idealPts, m)
        val locDist = meanDistance(path, ideal) / pitch
        if (locDist > 1.85f) continue
        val shapeDist = meanDistance(userShape, normalizeShape(ideal))
        val bonus = if (lexiconBoost(combined)) -0.45f else 0f
        val rank = locDist + shapeDist * 1.15f + (beam.syllables.size - 1) * 0.04f + bonus
        dedup[combined] = rank
    }
    return dedup.entries
        .sortedBy { it.value }
        .take(maxResults)
        .map { it.key }
}
