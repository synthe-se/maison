package maison.box.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import maison.box.contrast
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

private const val WIDTH = 192
private const val HEIGHT = 108
private const val INK = 0xEAE7E0

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BakedTest {
	private fun white(width: Int, height: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

	private fun ImageBitmap.at(x: Int, y: Int) = asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).getPixel(x, y)

	private fun red(color: Int) = Color.red(color)

	@Test
	fun `the picture is the screen's size, whatever it came as`() {
		val made = backdrop(white(300, 400), night = false, WIDTH, HEIGHT)
		assertEquals(WIDTH to HEIGHT, made.awake.width to made.awake.height)
	}

	/** The words keep their contrast over a white picture: the scrims are in it. */
	@Test
	fun `the scrims are in the picture, the bottom one not at rest`() {
		val made = backdrop(white(WIDTH, HEIGHT), night = false, WIDTH, HEIGHT)
		val left = made.awake.at(2, 2) and 0xFFFFFF
		assertTrue(contrast(INK, left) >= 4.5, "left ${Integer.toHexString(left)}")
		val bottom = made.awake.at(WIDTH - 2, HEIGHT - 2) and 0xFFFFFF
		assertTrue(contrast(INK, bottom) >= 4.5, "bottom ${Integer.toHexString(bottom)}")
		assertTrue(red(made.rest.at(WIDTH - 2, HEIGHT - 2)) > 250)
	}

	@Test
	fun `night's veil is in it too`() {
		val day = backdrop(white(WIDTH, HEIGHT), night = false, WIDTH, HEIGHT)
		val night = backdrop(white(WIDTH, HEIGHT), night = true, WIDTH, HEIGHT)
		assertTrue(red(night.rest.at(WIDTH - 2, 2)) < red(day.rest.at(WIDTH - 2, 2)))
	}

	@Test
	fun `a still has its corners cut, a banner to its edges, an icon in its middle`() {
		val banner = still(white(320, 180).asImageBitmap(), wide = true, density = 2f)
		val icon = still(white(96, 96).asImageBitmap(), wide = false, density = 2f)
		val middle = banner.height / 2
		assertEquals(0, Color.alpha(banner.at(0, 0)))
		assertEquals(Color.WHITE, banner.at(8, middle))
		assertEquals(Color.WHITE, icon.at(icon.width / 2, middle))
		assertTrue(red(icon.at(8, middle)) < 0x40)
	}
}
