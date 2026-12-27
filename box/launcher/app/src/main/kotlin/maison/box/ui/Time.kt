package maison.box.ui

import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import maison.box.House
import maison.box.R

private const val MS_PER_MINUTE = 60_000L
/** How far a digit rolls, of the line's height, and the part of the roll during which the two are both there. */
private const val ROLL_BY = 0.22f
private const val ROLL_OVERLAP = 0.6f
/** The clock's cache: ten digits, a colon, the letters of a half day. */
private const val GLYPHS = 16

/** The time, the date and what Maison says of the house; the time alone at rest, risen and drifting. */
@Composable
internal fun HomeTime(house: House?, resting: Boolean, chrome: () -> Float) {
	val now = rememberNow()
	val rise = restingRise(resting, now)
	Column(
		Modifier.padding(horizontal = Measure.safeX).graphicsLayer {
			translationY = rise().toPx()
			// a picture of its own, moved between two pixels: text drawn there steps from one to the next
			compositingStrategy = CompositingStrategy.Offscreen
		},
	) {
		Clock(now.value)
		if (house != null) Column(Modifier.faded(chrome)) { HouseLines(house) }
	}
}

/** The time, minute by minute, as long as someone looks. */
@Composable
private fun rememberNow(): State<LocalDateTime> {
	val lifecycle = LocalLifecycleOwner.current.lifecycle
	val now = remember { mutableStateOf(LocalDateTime.now()) }
	LaunchedEffect(lifecycle) {
		lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
			while (true) {
				now.value = LocalDateTime.now()
				delay(MS_PER_MINUTE - System.currentTimeMillis() % MS_PER_MINUTE)
			}
		}
	}
	return now
}

/**
 * How far up the time sits: it rises as the rest comes, then glides a little with each minute, so that no pixel stays
 * lit all night. Only with the minute: the screen is drawn again then anyway, and between two the box draws nothing.
 */
@Composable
private fun restingRise(resting: Boolean, now: State<LocalDateTime>): () -> Dp {
	val rise = remember { Animatable(0f) }
	LaunchedEffect(resting) {
		if (resting) {
			val since = now.value
			val risen = -Measure.restRise.value
			rise.animateTo(risen, tween(Measure.REST_RISE_MS))
			snapshotFlow { restDrift(ChronoUnit.MINUTES.between(since, now.value)).value }
				.collect { rise.animateTo(risen + it, tween(Measure.MINUTE_MS)) }
		} else if (rise.value != 0f) {
			rise.animateTo(0f, tween(Measure.WAKE_MS))
		}
	}
	return remember { { rise.value.dp } }
}

/** Where the time has drifted to after that many minutes of rest: up, down, and up again, from its place. */
internal fun restDrift(minutes: Long): Dp {
	val steps = (Measure.restFloat / Measure.restStep).roundToInt()
	return Measure.restStep * (abs((minutes + 3L * steps).mod(4 * steps) - 2 * steps) - steps)
}

@Composable
private fun Clock(now: LocalDateTime) {
	val locale = LocalConfiguration.current.locales[0]
	val date = remember(locale) { DateTimeFormatter.ofPattern(AndroidDateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale) }
	RollingTime(now.format(hoursFormat()))
	Text(now.format(date), style = Type.date, color = Palette.ink)
}

/** One line of the clock, measured once: where each of its glyphs sits, kerned, and each glyph alone. */
private class ClockLine(val words: String, measurer: TextMeasurer) {
	private val whole = measurer.measure(words, Type.clock)
	private val glyphs = words.map { measurer.measure(it.toString(), Type.clock) }
	private val places = words.indices.map { whole.getHorizontalPosition(it, usePrimaryDirection = true) }

	val size get() = whole.size

	// Counted from the end: 9:59 and 10:00 share their colon's place.
	fun char(back: Int) = words.getOrNull(words.lastIndex - back)
	fun glyph(back: Int): TextLayoutResult = glyphs[words.lastIndex - back]
	fun place(back: Int) = places[words.lastIndex - back]
}

/** The time, its changed digits rolling as the minute turns, the others gliding to their new place. Drawn, never composed, meanwhile. */
@Composable
internal fun RollingTime(words: String) {
	val measurer = rememberTextMeasurer(GLYPHS)
	val line = remember(words, measurer) { ClockLine(words, measurer) }
	var from by remember { mutableStateOf(line) }
	var to by remember { mutableStateOf(line) }
	val roll = remember { Animatable(1f) }
	LaunchedEffect(line) {
		if (line === to) return@LaunchedEffect
		roll.snapTo(0f)
		from = to
		to = line
		roll.animateTo(1f, tween(Measure.MINUTE_MS))
	}
	val size = with(LocalDensity.current) { line.size.let { it.width.toDp() to it.height.toDp() } }
	Spacer(
		Modifier
			.size(size.first, size.second)
			.semantics { text = AnnotatedString(words) }
			.drawBehind { drawRoll(from, to, roll.value) },
	)
}

private fun DrawScope.drawRoll(from: ClockLine, to: ClockLine, at: Float) {
	val by = size.height * ROLL_BY
	for (back in 0 until if (at < 1f) maxOf(from.words.length, to.words.length) else to.words.length) {
		val old = from.char(back)
		val new = to.char(back)
		if (at >= 1f || old == new) {
			val x = if (at >= 1f) to.place(back) else lerp(from.place(back), to.place(back), at)
			drawText(to.glyph(back), Palette.ink, Offset(x, 0f))
			continue
		}
		val gone = 1 - at / ROLL_OVERLAP
		val come = 1 - (1 - at) / ROLL_OVERLAP
		if (old != null && gone > 0f) drawText(from.glyph(back), Palette.ink, Offset(from.place(back), -by * at), alpha = gone)
		if (new != null && come > 0f) drawText(to.glyph(back), Palette.ink, Offset(to.place(back), by * (1 - at)), alpha = come)
	}
}

/** The time as the box is set to say it, 12 or 24 hours. */
@Composable
private fun hoursFormat(): DateTimeFormatter {
	val context = LocalContext.current
	val locale = LocalConfiguration.current.locales[0]
	val pattern = AndroidDateFormat.getBestDateTimePattern(locale, if (AndroidDateFormat.is24HourFormat(context)) "Hm" else "hm")
	return remember(pattern) { DateTimeFormatter.ofPattern(pattern, locale) }
}

private val ink = ColorFilter.tint(Palette.ink)

/** What Maison says: gone with it. */
@Composable
private fun HouseLines(house: House) {
	val hours = hoursFormat()
	val time = { ms: Long -> Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(hours) }
	Row(Modifier.padding(top = Measure.l), horizontalArrangement = Arrangement.spacedBy(Measure.xl)) {
		house.sunriseMs?.let { SunFact(R.drawable.ic_sunrise, R.string.sunrise, time(it)) }
		house.sunsetMs?.let { SunFact(R.drawable.ic_sunset, R.string.sunset, time(it)) }
	}
	Row(Modifier.padding(top = Measure.s), horizontalArrangement = Arrangement.spacedBy(Measure.xl)) {
		house.tempoToday?.let { TempoFact(R.string.tempo_today, it) }
		house.tempoTomorrow?.let { TempoFact(R.string.tempo_tomorrow, it) }
	}
}

/** Its icon and the time; the word is for whoever cannot see the icon. */
@Composable
private fun SunFact(icon: Int, words: Int, time: String) {
	val said = stringResource(words, time)
	Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = said }) {
		Image(painterResource(icon), null, Modifier.size(Measure.sunIcon), colorFilter = ink)
		Text(time, style = Type.house, color = Palette.ink, modifier = Modifier.padding(start = Measure.s))
	}
}

/** A Tempo color, in its word and its dot: never the color alone. */
@Composable
private fun TempoFact(line: Int, color: String) {
	val (word, dot) = when (color) {
		"BLUE" -> R.string.tempo_blue to Palette.tempoBlue
		"WHITE" -> R.string.tempo_white to Palette.tempoWhite
		"RED" -> R.string.tempo_red to Palette.tempoRed
		else -> return
	}
	Row(verticalAlignment = Alignment.CenterVertically) {
		Box(Modifier.size(Measure.dot).background(dot, CircleShape))
		Text(stringResource(line, stringResource(word)), style = Type.house, color = Palette.ink, modifier = Modifier.padding(start = Measure.s))
	}
}
