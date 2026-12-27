package maison.box.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OkHoldTest {
	private val hold = OkHold()

	@Test
	fun `a plain OK is nobody's rest`() {
		assertFalse(hold.swallows(isOk = true, down = true, at = 0))
		assertFalse(hold.swallows(isOk = true, down = false, at = 50))
	}

	@Test
	fun `once answered, the rest of the hold goes nowhere, until it is let go a while`() {
		hold.swallows(isOk = true, down = true, at = 0)
		assertTrue(hold.begin())
		assertTrue(hold.swallows(isOk = true, down = true, at = 600))
		assertTrue(hold.swallows(isOk = true, down = false, at = 700))
		// a remote that makes whole presses of a held key
		assertTrue(hold.swallows(isOk = true, down = true, at = 800))
		assertTrue(hold.swallows(isOk = true, down = false, at = 850))
		assertFalse(hold.swallows(isOk = true, down = true, at = 850 + Measure.HOLD_GAP_MS))
	}

	@Test
	fun `an arrow ends it`() {
		hold.swallows(isOk = true, down = true, at = 0)
		hold.begin()
		hold.swallows(isOk = true, down = false, at = 600)
		assertFalse(hold.swallows(isOk = false, down = true, at = 650))
		assertFalse(hold.swallows(isOk = true, down = true, at = 700))
	}

	@Test
	fun `a mouse's long press holds no OK`() {
		assertFalse(hold.begin())
		assertFalse(hold.swallows(isOk = true, down = true, at = 0))
	}
}
