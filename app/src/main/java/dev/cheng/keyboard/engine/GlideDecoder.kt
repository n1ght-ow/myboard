package dev.cheng.keyboard.engine

import dev.cheng.keyboard.ime.layout.PlacedKey
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.GlidePoint
import dev.cheng.keyboard.model.KeyKind
import kotlin.math.abs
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

fun resamplePath(points: List<GlidePoint>, n: Int = 20): List<Pair<Float, Float>> {
    if (points.isEmpty() || n <= 0) return emptyList()
    if (points.size == 1 || n == 1) {
        val p = points.first()
        return List(n) { p.x to p.y }
    }
    val raw = points.map { it.x to it.y }
    return resamplePolyline(raw, n)
}

private fun polylineLength(pts: List<Pair<Float, Float>>): Float {
    var total = 0f
    for (i in 1 until pts.size) {
        total += hypot(pts[i].first - pts[i - 1].first, pts[i].second - pts[i - 1].second)
    }
    return total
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
            val d = hypot(values[i].x - values[j].x, values[i].secondDistance(values[j]))
            if (d > 1f && d < minD) minD = d
        }
    }
    return if (minD.isFinite()) minD else 80f
}

private fun KeyCoord.secondDistance(other: KeyCoord): Float = y - other.y

private fun nearestLetterDists(
    x: Float,
    y: Float,
    coords: Map<Char, KeyCoord>,
    pitch: Float,
    count: Int,
    maxNormDist: Float,
): Map<Char, Float> {
    val maxDist = pitch * maxNormDist
    val out = HashMap<Char, Float>(count)
    coords.values
        .map { it.ch to hypot(it.x - x, it.y - y) }
        .filter { it.second <= maxDist }
        .sortedBy { it.second }
        .take(count)
        .forEach { (ch, dist) -> out[ch] = dist / pitch }
    return out
}

private fun meanDistance(a: List<Pair<Float, Float>>, b: List<Pair<Float, Float>>): Float {
    val n = min(a.size, b.size)
    if (n == 0) return Float.POSITIVE_INFINITY
    var sum = 0f
    for (i in 0 until n) {
        sum += hypot(a[i].first - b[i].first, a[i].second - b[i].second)
    }
    return sum / n
}

private fun bandedDtwMean(
    a: List<Pair<Float, Float>>,
    b: List<Pair<Float, Float>>,
    band: Int = 3,
): Float {
    val n = min(a.size, b.size)
    if (n == 0) return Float.POSITIVE_INFINITY
    val inf = 1e9f
    val prev = FloatArray(n + 1) { inf }
    val curr = FloatArray(n + 1) { inf }
    prev[0] = 0f
    for (i in 1..n) {
        curr.fill(inf)
        val jStart = max(1, i - band)
        val jEnd = min(n, i + band)
        val ax = a[i - 1].first
        val ay = a[i - 1].second
        for (j in jStart..jEnd) {
            val d = hypot(ax - b[j - 1].first, ay - b[j - 1].second)
            val bestPrev = min(prev[j - 1], min(prev[j], curr[j - 1]))
            curr[j] = d + bestPrev
        }
        System.arraycopy(curr, 0, prev, 0, n + 1)
    }
    return prev[n] / n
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

/**
 * Checks that every deduplicated letter of [idealPts] appears near the user's [userPts] in order,
 * returning (meanNormDist, maxNormDist) or null if any letter strays beyond [maxAllowedNorm].
 */
private fun monotonicKeyCoverage(
    idealPts: List<Pair<Float, Float>>,
    userPts: List<Pair<Float, Float>>,
    pitch: Float,
    maxAllowedNorm: Float,
): Pair<Float, Float>? {
    if (idealPts.isEmpty() || userPts.isEmpty()) return null
    val n = userPts.size
    var cursor = 0
    var sum = 0f
    var maxD = 0f
    val maxPx = maxAllowedNorm * pitch
    for (k in idealPts.indices) {
        val (kx, ky) = idealPts[k]
        val remaining = idealPts.size - 1 - k
        val hi = (n - 1 - remaining).coerceAtLeast(cursor)
        var bestIdx = cursor
        var bestDist = Float.POSITIVE_INFINITY
        for (j in cursor..hi) {
            val d = hypot(userPts[j].first - kx, userPts[j].second - ky)
            if (d < bestDist) {
                bestDist = d
                bestIdx = j
            }
        }
        if (bestDist > maxPx) return null
        val norm = bestDist / pitch
        sum += norm
        if (norm > maxD) maxD = norm
        cursor = bestIdx
    }
    return (sum / idealPts.size) to maxD
}

private fun decodeWordGlide(
    points: List<GlidePoint>,
    coords: Map<Char, KeyCoord>,
    vocab: List<Pair<String, Int>>,
    maxResults: Int,
): List<Candidate> {
    if (points.size < 2 || coords.isEmpty() || vocab.isEmpty()) return emptyList()
    val pitch = estimateKeyPitch(coords)
    val start = points.first()
    val end = points.last()
    val startMap = nearestLetterDists(start.x, start.y, coords, pitch, count = 4, maxNormDist = 1.40f)
    val endMap = nearestLetterDists(end.x, end.y, coords, pitch, count = 4, maxNormDist = 1.40f)
    if (startMap.isEmpty() || endMap.isEmpty()) return emptyList()

    val n = 20
    val resampled = resamplePath(points, n)
    val userLen = polylineLength(resampled).coerceAtLeast(1f)
    val userShape = normalizeShape(resampled)
    val bestByWord = HashMap<String, Pair<Int, Float>>()

    for ((rawWord, freq) in vocab) {
        val word = rawWord.lowercase()
        if (word.length < 2) continue
        val startDist = startMap[word.first()] ?: continue
        val endDist = endMap[word.last()] ?: continue
        val idealPts = wordPolyline(word, coords) ?: continue
        val coverage = monotonicKeyCoverage(idealPts, resampled, pitch, maxAllowedNorm = 1.65f) ?: continue
        val ideal = resamplePolyline(idealPts, n)
        val dtwLoc = bandedDtwMean(resampled, ideal, band = 3) / pitch
        if (dtwLoc > 1.55f) continue
        val idealLen = polylineLength(ideal).coerceAtLeast(1f)
        val lenPenalty = 0.22f * abs(ln(idealLen / userLen))
        val shapeDist = meanDistance(userShape, normalizeShape(ideal))
        val freqBonus = 0.085f * ln(freq.coerceAtLeast(1).toFloat())
        val score = dtwLoc +
            shapeDist * 0.45f +
            coverage.first * 0.25f +
            0.55f * (startDist + endDist) +
            lenPenalty -
            freqBonus
        val prev = bestByWord[word]
        if (prev == null || score < prev.second) {
            bestByWord[word] = freq to score
        }
    }

    return bestByWord.entries
        .sortedBy { it.value.second }
        .take(maxResults)
        .map { (word, meta) -> Candidate(word, word, meta.first) }
}

fun decodeEnglishGlide(
    points: List<GlidePoint>,
    coords: Map<Char, KeyCoord>,
    vocab: List<Pair<String, Int>>,
    maxResults: Int = 6,
): List<Candidate> = decodeWordGlide(points, coords, vocab, maxResults)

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
    vocab: List<Pair<String, Int>> = emptyList(),
): List<String> {
    if (points.size < 2 || coords.isEmpty()) return emptyList()
    if (vocab.isNotEmpty()) {
        val fromVocab = decodeWordGlide(points, coords, vocab, maxResults)
        if (fromVocab.isNotEmpty()) return fromVocab.map { it.text }
    }
    if (syllables.isEmpty()) return emptyList()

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
        nearestLetterDists(path[idx].first, path[idx].second, coords, pitch, count = 4, maxNormDist = 1.45f).keys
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
        val locDist = bandedDtwMean(path, ideal, band = 3) / pitch
        if (locDist > 1.85f) continue
        val shapeDist = meanDistance(userShape, normalizeShape(ideal))
        val bonus = if (lexiconBoost(combined)) -0.45f else 0f
        val rank = locDist + shapeDist * 0.65f + (beam.syllables.size - 1) * 0.04f + bonus
        dedup[combined] = rank
    }
    return dedup.entries
        .sortedBy { it.value }
        .take(maxResults)
        .map { it.key }
}
