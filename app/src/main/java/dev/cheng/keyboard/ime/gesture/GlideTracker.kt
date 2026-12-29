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
            if (step >= 6f) {
                totalLength += step
                points += GlidePoint(x, y, time)
            }
        }
        val dx = abs(x - startX)
        if (dx > maxAbsDx) maxAbsDx = dx
        if (key != null && key.kind == KeyKind.Letter) {
            distinctLetters += key.id
        }
        var justActivated = false
        if (!active) {
            val minLen = refKeyWidth * 1.15f
            val horizontalEnough = maxAbsDx >= refKeyWidth * 0.65f || distinctLetters.size >= 3
            if (totalLength >= minLen && distinctLetters.size >= 2 && horizontalEnough) {
                active = true
                justActivated = true
            }
        }
        return if (active) {
            val trail = if (points.size <= 28) points.toList() else points.subList(points.size - 28, points.size).toList()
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
        points.clear()
        distinctLetters.clear()
    }

    private companion object {
        val Inactive = GlideMoveResult(justActivated = false, active = false, trailPoints = emptyList())
    }
}
