package maison.box.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import maison.box.SCRIM_APPS
import maison.box.SCRIM_BOTTOM
import maison.box.SCRIM_LEFT
import maison.box.SCRIM_NIGHT
import maison.box.fall

private const val SCRIM_STEPS = 12
private const val SCRIM_LEFT_HOLD = 0.34f
private const val SCRIM_LEFT_END = 0.86f
private const val SCRIM_BOTTOM_HOLD = 0.34f
private const val SCRIM_BOTTOM_END = 0.78f

/**
 * The day's picture as the screen shows it, its veil and scrims already in it: one opaque picture to
 * draw, where a box's small GPU would blend four full screens again at every image of an animation.
 */
internal class Backdrop(
	/** Under the home: every scrim. */
	val awake: ImageBitmap,
	/** At rest: nothing left to read at the bottom, the picture has the room back. */
	val rest: ImageBitmap,
)

/** [picture] cropped to [width] x [height] under its scrims, night's veil too. Slow: never on the main thread. */
internal fun backdrop(picture: Bitmap, night: Boolean, width: Int, height: Int): Backdrop {
	val source = picture.asImageBitmap()
	val left = Brush.horizontalGradient(*scrim(SCRIM_LEFT, SCRIM_LEFT_HOLD, SCRIM_LEFT_END))
	val bottom = Brush.verticalGradient(*scrim(SCRIM_BOTTOM, SCRIM_BOTTOM_HOLD, SCRIM_BOTTOM_END).reversedStops())
	val rest = baked(width, height) {
		drawCropped(source)
		if (night) drawRect(Palette.ground, alpha = SCRIM_NIGHT)
		drawRect(left)
	}
	val awake = baked(width, height) {
		drawImage(rest)
		drawRect(bottom)
	}
	return Backdrop(awake.onGpu(), rest.onGpu())
}

/** The ground held then falling away softly: no line shows on any picture. */
private fun scrim(alpha: Float, hold: Float, end: Float) =
	Array(SCRIM_STEPS + 1) { step ->
		val at = step.toFloat() / SCRIM_STEPS
		at to Palette.ground.copy(alpha = alpha * fall(at, hold, end))
	}

private fun <T> Array<Pair<Float, T>>.reversedStops() = map { (at, color) -> 1 - at to color }.reversed().toTypedArray()

/**
 * The screen's ground: the picture, a new one fading in over the last, [chrome] taking the bottom
 * scrim away at rest, the apps' page shaded. Everything animated is read as it is drawn: an image of
 * a fade composes nothing.
 */
@Composable
internal fun BackdropLayer(backdrop: Backdrop?, shaded: Boolean, chrome: () -> Float) {
	val shade by animateFloatAsState(if (shaded) SCRIM_APPS else 0f, tween(Measure.PAGE_MS), label = "shade")
	var before by remember { mutableStateOf<Backdrop?>(null) }
	var now by remember { mutableStateOf(backdrop) }
	val into = remember { Animatable(1f) }
	LaunchedEffect(backdrop) {
		if (backdrop === now) return@LaunchedEffect
		into.snapTo(0f)
		before = now
		now = backdrop
		into.animateTo(1f, tween(Measure.PAGE_MS))
		before = null
	}
	Spacer(
		Modifier.fillMaxSize().drawBehind {
			val fading = into.value < 1f
			val last = before
			if (now == null || (fading && last == null)) drawRect(Palette.ground)
			if (fading && last != null) drawBackdrop(last, chrome(), 1f)
			now?.let { drawBackdrop(it, chrome(), into.value) }
			if (shade > 0f) drawRect(Palette.ground, alpha = shade)
		},
	)
}

private fun DrawScope.drawBackdrop(backdrop: Backdrop, chrome: Float, alpha: Float) {
	val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
	if (chrome < 1f) drawImage(backdrop.rest, dstSize = whole, alpha = alpha)
	if (chrome > 0f) drawImage(backdrop.awake, dstSize = whole, alpha = alpha * chrome)
}
