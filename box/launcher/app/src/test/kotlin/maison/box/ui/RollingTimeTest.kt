package maison.box.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "fr-w960dp-h540dp-xhdpi")
class RollingTimeTest {
	@get:Rule
	val compose = createComposeRule()

	private var words by mutableStateOf("")

	private fun shot(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

	/** Turned from [before], the time ends as it is drawn when nothing rolled; between, both are half there. */
	private fun assertRolls(before: String, after: String) {
		words = after
		compose.setContent { Box(Modifier.size(400.dp, 120.dp)) { RollingTime(words) } }
		val still = shot()
		words = before
		compose.waitForIdle()
		compose.mainClock.autoAdvance = false
		words = after
		compose.mainClock.advanceTimeBy(Measure.MINUTE_MS / 2L)
		assertFalse(shot().sameAs(still), "it jumped to its new digits")
		compose.mainClock.advanceTimeBy(Measure.MINUTE_MS.toLong())
		assertTrue(shot().sameAs(still), "it did not end on its new digits")
	}

	@Test
	fun `the minute turns, its digit rolls`() = assertRolls("12:34", "12:35")

	@Test
	fun `ten o'clock, one digit more`() = assertRolls("9:59", "10:00")

	@Test
	fun `one o'clock on a half day, one digit less`() = assertRolls("12:59 PM", "1:00 PM")
}
