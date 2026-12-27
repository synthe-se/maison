package maison.box.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

/*
 * Pictures made once, off the main thread, as the screen shows them: what a small GPU would clip,
 * scale and blend again at every image of an animation is already in them.
 */

/** A picture drawn by [draw]; [density] is what its dp are worth. */
internal fun baked(width: Int, height: Int, density: Float = 1f, hasAlpha: Boolean = false, draw: DrawScope.() -> Unit) =
	ImageBitmap(width, height, hasAlpha = hasAlpha).also {
		CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(it), Size(width.toFloat(), height.toFloat()), draw)
	}

/**
 * Moved to the GPU's own memory: nothing to send it at the first image that shows it, nor on each return
 * home. This one is given back at once: behind another app, no collection may come for it in hours.
 */
internal fun ImageBitmap.onGpu(): ImageBitmap {
	val made = asAndroidBitmap()
	return made.copy(Bitmap.Config.HARDWARE, false)?.asImageBitmap()?.also { made.recycle() } ?: this
}

/** [source] over the whole, what overflows cut evenly. */
internal fun DrawScope.drawCropped(source: ImageBitmap) {
	val scale = maxOf(size.width / source.width, size.height / source.height)
	val shown = IntSize(
		(size.width / scale).roundToInt().coerceIn(1, source.width),
		(size.height / scale).roundToInt().coerceIn(1, source.height),
	)
	drawImage(
		source,
		srcOffset = IntOffset((source.width - shown.width) / 2, (source.height - shown.height) / 2),
		srcSize = shown,
		dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
		filterQuality = FilterQuality.Medium,
	)
}

/**
 * An app's whole still, for a screen of [density]: its card, corners and hairline, a TV banner
 * ([wide]) cropped over it, a phone app's square icon whole in its middle. As large as it ever gets, moved.
 */
internal fun still(source: ImageBitmap, wide: Boolean, density: Float): ImageBitmap {
	val across = (Measure.stillW.value * density * Measure.MOVE_SCALE).roundToInt()
	val down = (Measure.stillH.value * density * Measure.MOVE_SCALE).roundToInt()
	return baked(across, down, density * Measure.MOVE_SCALE, hasAlpha = true) {
		val corner = CornerRadius(Measure.radiusCard.toPx())
		clipPath(Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, corner)) }) {
			drawRect(Palette.raised)
			if (wide) drawCropped(source) else drawWhole(source, Measure.l.toPx())
		}
		val line = Measure.hairline.toPx()
		drawRoundRect(
			Palette.line,
			Offset(line / 2, line / 2),
			Size(size.width - line, size.height - line),
			CornerRadius(corner.x - line / 2),
			Stroke(line),
		)
	}.onGpu()
}

private fun DrawScope.drawWhole(source: ImageBitmap, inset: Float) {
	val scale = minOf((size.width - inset * 2) / source.width, (size.height - inset * 2) / source.height)
	val shown = IntSize((source.width * scale).roundToInt(), (source.height * scale).roundToInt())
	val at = IntOffset(((size.width - shown.width) / 2).roundToInt(), ((size.height - shown.height) / 2).roundToInt())
	drawImage(source, dstOffset = at, dstSize = shown, filterQuality = FilterQuality.Medium)
}
