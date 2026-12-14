package io.github.raibowsky.audiobookkit

/** 儲存相對於整個安全可動範圍的位置，底欄高度變化不會改寫它。 */
internal data class FloatPosition(val x: Float = 1f, val y: Float = 1f, val docked: Boolean = true)

/** 浮動鍵左上角的像素座標。 */
internal data class FloatPoint(val x: Float, val y: Float)

internal data class FloatBounds(
    val width: Float,
    val height: Float,
    val pillWidth: Float,
    val pillHeight: Float,
    val edge: Float,
    val top: Float,
    val bottom: Float,
    val dockTop: Float,
    val dockThreshold: Float,
    val snapDistance: Float,
) {
    private val roomX = (width - pillWidth.coerceAtLeast(0f)).coerceAtLeast(0f)
    private val minX = edge.coerceIn(0f, roomX / 2f)
    private val maxX = roomX - minX
    private val maxY = (height - bottom.coerceAtLeast(0f) - pillHeight.coerceAtLeast(0f)).coerceAtLeast(0f)
    private val minY = top.coerceIn(0f, maxY)
    private val dx = maxX - minX
    private val dy = maxY - minY

    /** 拖曳時允許越過底欄，才能把浮動鍵停回底部。 */
    fun clamp(x: Float, y: Float) = FloatPoint(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))

    fun drop(x: Float, y: Float): FloatPosition {
        val point = clamp(x, y)
        val offset = point.x - minX
        if (maxY - point.y <= dockThreshold.coerceAtLeast(0f)) {
            return FloatPosition(x = if (offset < dx / 2f) 0f else 1f)
        }
        val snap = snapDistance.coerceIn(0f, dx * 0.25f)
        val fraction = when {
            offset <= snap -> 0f
            dx - offset <= snap -> 1f
            else -> offset / dx
        }
        return FloatPosition(fraction, (point.y - minY) / dy, docked = false)
    }

    /** 只在顯示時避開底欄，收合或旋轉後可從原本比例重新定位。 */
    fun place(position: FloatPosition): FloatPoint {
        val floor = (dockTop - pillHeight.coerceAtLeast(0f)).coerceIn(0f, maxY)
        if (position.docked) return FloatPoint(if (position.x < 0.5f) minX else maxX, floor)
        val x = minX + position.x.coerceIn(0f, 1f) * dx
        val y = minY + position.y.coerceIn(0f, 1f) * dy
        return FloatPoint(x, minOf(y, floor))
    }
}
