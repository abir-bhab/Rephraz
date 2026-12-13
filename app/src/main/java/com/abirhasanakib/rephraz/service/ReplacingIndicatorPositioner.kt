// app/src/main/java/com/abirhasanakib/rephraz/service/ReplacingIndicatorPositioner.kt
package com.abirhasanakib.rephraz.service

/**
 * Pure-Kotlin screen rectangle mirroring `android.graphics.Rect` so overlay placement
 * math can be exhaustively verified with JVM unit tests.
 */
data class ScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun intersects(other: ScreenRect): Boolean =
        !isEmpty && !other.isEmpty &&
            left < other.right && other.left < right &&
            top < other.bottom && other.top < bottom
}

/**
 * Pure-Kotlin placement calculator for the tiny replacement progress spinner (Item 1).
 *
 * Placement rules:
 * 1. Anchor to the active editable field's screen bounds, keeping the ~40dp cancel touch
 *    area outside the text bounds whenever space exists (right of field, then directly
 *    above/below its right edge) so it never covers text or steals typing taps.
 * 2. For very large / full-screen fields (e.g. Notes), anchor to the bottom-right corner
 *    of the visible field area (above any docked IME).
 * 3. If bounds are stale, off-screen, obscured, or overlapped by a floating keyboard,
 *    return [Placement.Hidden] rather than floating in the wrong place.
 * 4. Only if no field bounds could be read at all, fall back to bottom-centre so the
 *    caller can record `INDICATOR_FALLBACK` in [ServiceDiagnostics].
 */
object ReplacingIndicatorPositioner {

    sealed class Placement {
        data class Anchored(
            val x: Int,
            val y: Int,
            val anchor: String
        ) : Placement()

        data class FallbackBottomCenter(
            val x: Int,
            val y: Int,
            val reason: String
        ) : Placement()

        data class Hidden(
            val reason: String
        ) : Placement()
    }

    fun compute(
        fieldBounds: ScreenRect?,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int = 0,
        bottomInsetPx: Int = 0,
        imeBounds: ScreenRect? = null,
        touchSizePx: Int,
        gapPx: Int,
        edgeMarginPx: Int,
        largeFieldHeightThresholdPx: Int
    ): Placement {
        if (screenWidthPx <= 0 || screenHeightPx <= 0 || touchSizePx <= 0) {
            return Placement.Hidden("invalid_display_metrics")
        }

        val safeTop = topInsetPx.coerceIn(0, screenHeightPx)
        val safeBottomBase = (screenHeightPx - bottomInsetPx.coerceAtLeast(0)).coerceAtLeast(safeTop)

        val validIme = imeBounds?.takeIf { !it.isEmpty }
        val isFloatingIme = validIme != null &&
            validIme.width < (screenWidthPx * 0.85f).toInt()

        val bottomLimit = if (validIme != null && !isFloatingIme && validIme.top > safeTop) {
            minOf(safeBottomBase, validIme.top)
        } else {
            safeBottomBase
        }

        // Case 1: No readable field bounds at all -> explicit bottom-centre fallback.
        if (fieldBounds == null || fieldBounds.isEmpty) {
            val maxX = (screenWidthPx - touchSizePx - edgeMarginPx).coerceAtLeast(0)
            val fallbackX = ((screenWidthPx - touchSizePx) / 2).coerceIn(
                edgeMarginPx.coerceAtMost(maxX),
                maxX
            )
            val maxY = (bottomLimit - touchSizePx).coerceAtLeast(safeTop)
            val fallbackY = (bottomLimit - touchSizePx - edgeMarginPx * 3).coerceIn(safeTop, maxY)
            return Placement.FallbackBottomCenter(
                x = fallbackX,
                y = fallbackY,
                reason = "no_field_bounds"
            )
        }

        // Case 2: Field bounds are off-screen or completely outside usable vertical band -> hide.
        if (fieldBounds.right <= 0 ||
            fieldBounds.left >= screenWidthPx ||
            fieldBounds.bottom <= safeTop ||
            fieldBounds.top >= screenHeightPx
        ) {
            return Placement.Hidden("field_offscreen")
        }

        // Floating keyboard overlapping the field makes bounds unreliable -> hide rather than float wrongly.
        if (isFloatingIme && fieldBounds.intersects(validIme)) {
            return Placement.Hidden("floating_ime_overlap")
        }

        val visibleLeft = maxOf(fieldBounds.left, 0)
        val visibleRight = minOf(fieldBounds.right, screenWidthPx)
        val visibleTop = maxOf(fieldBounds.top, safeTop)
        val visibleBottom = minOf(fieldBounds.bottom, bottomLimit)

        val visibleWidth = visibleRight - visibleLeft
        val visibleHeight = visibleBottom - visibleTop
        if (visibleWidth < (touchSizePx / 2).coerceAtLeast(1) ||
            visibleHeight < (touchSizePx / 3).coerceAtLeast(1)
        ) {
            return Placement.Hidden("field_obscured_or_stale")
        }

        val maxX = (screenWidthPx - touchSizePx - edgeMarginPx).coerceAtLeast(0)
        val minX = edgeMarginPx.coerceAtMost(maxX)
        val maxY = (bottomLimit - touchSizePx).coerceAtLeast(safeTop)
        val isLargeField = visibleHeight >= largeFieldHeightThresholdPx

        // Priority 1: Immediately to the right of the field (completely outside text bounds).
        if (visibleRight + gapPx + touchSizePx <= screenWidthPx - edgeMarginPx) {
            val x = visibleRight + gapPx
            val rawY = if (isLargeField) {
                visibleBottom - touchSizePx
            } else {
                visibleTop + (visibleHeight - touchSizePx) / 2
            }
            val y = rawY.coerceIn(safeTop, maxY)
            return Placement.Anchored(x = x, y = y, anchor = "right_of_field")
        }

        // Priority 2: For normal-height inputs spanning screen width, sit directly above the
        // right edge of the field — completely outside the text bounds so taps never steal focus/typing.
        if (!isLargeField && visibleTop - gapPx - touchSizePx >= safeTop) {
            val x = (visibleRight - touchSizePx).coerceIn(minX, maxX)
            val y = visibleTop - gapPx - touchSizePx
            return Placement.Anchored(x = x, y = y, anchor = "above_right_edge")
        }

        // Priority 3: Directly below the right edge of the field (still completely outside text bounds).
        if (visibleBottom + gapPx + touchSizePx <= bottomLimit) {
            val x = (visibleRight - touchSizePx).coerceIn(minX, maxX)
            val y = visibleBottom + gapPx
            return Placement.Anchored(x = x, y = y, anchor = "below_right_edge")
        }

        // Priority 4: Very large / full-screen field (e.g. Notes) with no outside room ->
        // bottom-right corner of that field, still beside the text area.
        val x = (visibleRight - touchSizePx - edgeMarginPx).coerceIn(minX, maxX)
        val y = (visibleBottom - touchSizePx - edgeMarginPx).coerceIn(safeTop, maxY)
        return Placement.Anchored(x = x, y = y, anchor = "large_field_bottom_right")
    }
}
