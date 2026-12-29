package dev.cheng.keyboard.ime.gesture

import dev.cheng.keyboard.model.GlidePoint
import dev.cheng.keyboard.model.KeyKind
import dev.cheng.keyboard.model.KeyModel
import kotlin.math.abs
import kotlin.math.hypot

data class GlideMoveResult(
    val justActivated: Boolean,
    val active: Boolean,
    val trailPoints: List<GlidePoint>,
)

class GlideTracker {
    private val points = ArrayList<GlidePoint>(64)
    private val distinctLetters = LinkedHashSet<String>()
    private var enabled = false
    private var startX = 0f
    private var startY = 0f
    private var totalLength = 0f
    private var maxAbsDx = 0f
    private var maxAbsDy = 0f
    private var refKeyWidth = 90f
    private var active = false

    val isActive: Boolean get() = active

    fun begin(
        key: KeyModel,
        x: Float,
        y: Float,
        time: Long,
        enabled: Boolean,
        refKeyWidthPx: Float,
    ) {
        abort()
        if (!enabled || key.kind != KeyKind.Letter) return
        this.enabled = true
        this.refKeyWidth = refKeyWidthPx.coerceAtLeast(24f)
        startX = x
        startY = y
        points += GlidePoint(x, y, time)
        distinctLetters += key.id
    }

    fun move(
        key: KeyModel?,
        x: Float,
        y: Float,
        time: Long,
        gestureBlocked: Boolean,
    ): GlideMoveResult {
        if (!enabled) return Inactive
        if (gestureBlocked) {
            abort()
            return Inactive
        }
        val last = points.lastOrNull()
        if (last != null) {
            val step = hypot(x - last.x, y - last.y)
            if (step >= 5f) {
                totalLength += step
                points += GlidePoint(x, y, time)
            }
        }
        val dx = abs(x - startX)
        val dy = abs(y - startY)
        if (dx > maxAbsDx) maxAbsDx = dx
        if (dy > maxAbsDy) maxAbsDy = dy
        if (key != null && key.kind == KeyKind.Letter) {
            distinctLetters += key.id
        }
        var justActivated = false
        if (!active) {
            val multiKeyGlide = distinctLetters.size >= 3 && totalLength >= refKeyWidth * 1.30f
            val twoKeyHorizontal =
                distinctLetters.size >= 2 &&
                    totalLength >= refKeyWidth * 1.15f &&
                    maxAbsDx >= refKeyWidth * 0.72f &&
                    maxAbsDx >= maxAbsDy * 0.55f
            if (multiKeyGlide || twoKeyHorizontal) {
                active = true
                justActivated = true
            }
        }
        return if (active) {
            val cutoff = time - 260L
            val recentStart = points.indexOfFirst { it.time >= cutoff }.let { if (it < 0) points.lastIndex else it }
            val windowStart = maxOf(recentStart, (points.size - 44).coerceAtLeast(0))
            val trail = if (points.size - windowStart >= 2) {
                points.subList(windowStart, points.size).toList()
            } else if (points.size >= 2) {
                points.subList(points.size - 2, points.size).toList()
            } else {
                points.toList()
            }
            GlideMoveResult(justActivated = justActivated, active = true, trailPoints = trail)
        } else {
            Inactive
        }
    }

    fun finish(): List<GlidePoint>? {
        val result = if (active && points.size >= 2) points.toList() else null
        abort()
        return result
    }

    fun abort() {
        enabled = false
        active = false
        totalLength = 0f
        maxAbsDx = 0f
        maxAbsDy = 0f
        points.clear()
        distinctLetters.clear()
    }

    private companion object {
        val Inactive = GlideMoveResult(justActivated = false, active = false, trailPoints = emptyList())
    }
}
