package maison.box.ui

import android.content.Intent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import maison.box.BoxApp
import maison.box.HomeState
import maison.box.House
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Longer than a long press takes. */
private const val HELD_MS = 1_200L

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "fr-w960dp-h540dp-xhdpi")
class HomeScreenTest {
	@get:Rule
	val compose = createComposeRule()

	private val actions = HomeActions({}, {}, {}, {}, {})

	private fun app(name: String) = BoxApp(name, name, ImageBitmap(16, 9), false, Intent(), 0)

	private fun show(house: House? = null, others: Boolean = true) {
		val iris = app("Iris")
		compose.setContent {
			HomeScreen(HomeState(listOfNotNull(iris, app("Twitch").takeIf { others }), listOf("Iris"), house, null, "Credit", "Paramètres"), actions)
		}
		compose.waitForIdle()
	}

	@Test
	fun `favorites show, the rest waits behind the plus`() {
		show()
		compose.onNodeWithText("Iris").assertIsDisplayed()
		compose.onNodeWithText("Twitch").assertDoesNotExist()
		compose.onNodeWithTag(PLUS_TAG, useUnmergedTree = true).assertIsDisplayed()
	}

	@Test
	fun `nothing left to add, no plus`() {
		show(others = false)
		compose.onNodeWithTag(PLUS_TAG, useUnmergedTree = true).assertDoesNotExist()
	}

	@Test
	fun `no house system, no house line`() {
		show()
		compose.onNodeWithText("Tempo bleu").assertDoesNotExist()
	}

	@Test
	fun `what the house says shows, the sun for whoever cannot see the icon too`() {
		show(House(1, 3_600_000, null, false, "BLUE", "RED"))
		compose.onNodeWithText("Tempo bleu").assertIsDisplayed()
		compose.onNodeWithText("Demain rouge").assertIsDisplayed()
		compose.onNodeWithContentDescription("Lever", substring = true, useUnmergedTree = true).assertExists()
	}

	/** The key that wakes opens nothing: the next one does. */
	@Test
	fun `at rest, the first key only wakes`() {
		val opened = mutableListOf<String>()
		val iris = app("Iris")
		compose.setContent {
			HomeScreen(HomeState(listOf(iris), listOf("Iris")), HomeActions({ opened += it.name }, {}, {}, {}, {}))
		}
		compose.waitForIdle()
		compose.mainClock.autoAdvance = false
		compose.mainClock.advanceTimeBy(Measure.REST_AFTER_MS + Measure.REST_FADE_MS + 100)
		compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
		compose.mainClock.advanceTimeBy(100)
		assertEquals(emptyList(), opened)
		compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
		compose.mainClock.advanceTimeBy(100)
		assertEquals(listOf("Iris"), opened)
	}

	/** Behind another app no rest is counted: the first key back home opens, it does not wake. */
	@Test
	fun `back from a long film, the home is awake`() {
		val opened = mutableListOf<String>()
		val owner = object : LifecycleOwner {
			override val lifecycle = LifecycleRegistry(this)
		}
		compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
		compose.setContent {
			CompositionLocalProvider(LocalLifecycleOwner provides owner) {
				HomeScreen(HomeState(listOf(app("Iris")), listOf("Iris")), HomeActions({ opened += it.name }, {}, {}, {}, {}))
			}
		}
		compose.waitForIdle()
		compose.mainClock.autoAdvance = false
		compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
		compose.mainClock.advanceTimeBy(Measure.REST_AFTER_MS * 2)
		compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
		compose.mainClock.advanceTimeBy(100)
		compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
		compose.mainClock.advanceTimeBy(100)
		assertEquals(listOf("Iris"), opened)
	}

	/** The time moves with the minutes, by little, and comes back: no pixel stays lit, none is far from its place. */
	@Test
	fun `at rest, the time drifts and comes back`() {
		val drift = (0L..24L).map { restDrift(it).value }
		assertEquals(0f, drift.first())
		assertEquals(0f, drift.last())
		assertEquals(Measure.restFloat.value, drift.max())
		assertEquals(-Measure.restFloat.value, drift.min())
		assertEquals(setOf(Measure.restStep.value), drift.zipWithNext { a, b -> kotlin.math.abs(a - b) }.toSet())
	}

	/** Held, OK gives the options and nothing else: what is left of the hold is not a click on the first of them. */
	@Test
	fun `a held OK gives the options, and opens nothing`() {
		val opened = mutableListOf<String>()
		val iris = app("Iris")
		compose.setContent {
			HomeScreen(HomeState(listOf(iris), listOf("Iris")), HomeActions({ opened += it.name }, {}, {}, {}, {}))
		}
		compose.waitForIdle()
		compose.onRoot().performKeyInput {
			keyDown(Key.DirectionCenter)
			advanceEventTime(HELD_MS)
			keyUp(Key.DirectionCenter)
		}
		compose.waitForIdle()
		compose.onNodeWithText("Ouvrir").assertIsDisplayed()
		assertEquals(emptyList(), opened)
		// a remote that makes whole presses of a held key goes on a moment after the options are there
		compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
		compose.waitForIdle()
		assertEquals(emptyList(), opened)
		compose.onNodeWithText("Ouvrir").assertIsDisplayed()
		// let go for good, OK chooses: move, take off, open
		compose.onRoot().performKeyInput {
			advanceEventTime(Measure.HOLD_GAP_MS + 100)
			pressKey(Key.DirectionDown)
			pressKey(Key.DirectionDown)
			pressKey(Key.DirectionCenter)
		}
		compose.waitForIdle()
		assertEquals(listOf("Iris"), opened)
	}

	/** In the rows of every app, up goes up a row; the tab is above the first row only. */
	@Test
	fun `among all the apps, up from the second row is the first row`() {
		val opened = mutableListOf<String>()
		val apps = (1..Measure.COLUMNS + 2).map { app("App $it") }
		compose.setContent {
			HomeScreen(HomeState(apps, listOf("App 1")), HomeActions({ opened += it.name }, {}, {}, {}, {}))
		}
		compose.waitForIdle()
		// to the tab, to Applications, into its rows, down a row, and back up
		for (key in listOf(Key.DirectionUp, Key.DirectionRight, Key.DirectionDown, Key.DirectionDown, Key.DirectionUp, Key.DirectionCenter)) {
			compose.onRoot().performKeyInput { pressKey(key) }
			compose.waitForIdle()
		}
		assertEquals(1, opened.size)
		assert(opened.single() in apps.take(Measure.COLUMNS).map { it.name }) { "opened ${opened.single()}, not in the first row" }
	}

	/** On the page that shows: the other one is made too, and placed nowhere. */
	private val placed = SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }

	private fun still(name: String) = compose.onAllNodesWithContentDescription(name, useUnmergedTree = true).filterToOne(placed)

	private fun assertHidden(name: String) = compose.onAllNodes(hasText(name) and placed).assertCountEquals(0)

	private fun showMouse(opened: MutableList<String> = mutableListOf(), favored: MutableList<List<String>> = mutableListOf()) {
		val apps = listOf(app("Iris"), app("Twitch"))
		compose.setContent {
			HomeScreen(HomeState(apps, listOf("Iris", "Twitch")), HomeActions({ opened += it.name }, {}, {}, {}, { favored += it }))
		}
		compose.waitForIdle()
	}

	@Test
	fun `a click opens, as OK does`() {
		val opened = mutableListOf<String>()
		showMouse(opened)
		still("Twitch").performMouseInput { click() }
		compose.waitForIdle()
		assertEquals(listOf("Twitch"), opened)
	}

	@Test
	fun `a right click gives the options, and opens nothing`() {
		val opened = mutableListOf<String>()
		showMouse(opened)
		still("Iris").performMouseInput { rightClick() }
		compose.waitForIdle()
		compose.onNodeWithText("Ouvrir").assertIsDisplayed()
		assertEquals(emptyList(), opened)
	}

	@Test
	fun `a held click gives the options too`() {
		showMouse()
		still("Iris").performMouseInput { longClick() }
		compose.waitForIdle()
		compose.onNodeWithText("Ouvrir").assertIsDisplayed()
	}

	@Test
	fun `a click beside the options closes them`() {
		val opened = mutableListOf<String>()
		showMouse(opened)
		still("Iris").performMouseInput { rightClick() }
		compose.waitForIdle()
		still("Twitch").performMouseInput { click() }
		compose.waitForIdle()
		compose.onNodeWithText("Ouvrir").assertDoesNotExist()
		assertEquals(emptyList(), opened)
	}

	@Test
	fun `moving, a click puts it where it is clicked`() {
		val favored = mutableListOf<List<String>>()
		showMouse(favored = favored)
		still("Iris").performMouseInput { rightClick() }
		compose.waitForIdle()
		compose.onNodeWithText("Déplacer").performMouseInput { click() }
		compose.waitForIdle()
		still("Twitch").performMouseInput { click() }
		compose.waitForIdle()
		assertEquals(listOf(listOf("Twitch", "Iris")), favored)
	}

	/** The pointer that wakes opens nothing while the home comes back: the next click does. */
	@Test
	fun `at rest, the first click only wakes`() {
		val opened = mutableListOf<String>()
		showMouse(opened)
		compose.mainClock.autoAdvance = false
		compose.mainClock.advanceTimeBy(Measure.REST_AFTER_MS + Measure.REST_FADE_MS + 100)
		still("Iris").performMouseInput { click() }
		compose.mainClock.advanceTimeBy(Measure.REST_FADE_MS + 100L)
		assertEquals(emptyList(), opened)
		still("Iris").performMouseInput { click() }
		compose.mainClock.advanceTimeBy(100)
		assertEquals(listOf("Iris"), opened)
	}

	private lateinit var back: OnBackPressedDispatcher

	/** A home that keeps what it is told, as the real one does. */
	private fun showKeeping(names: List<String>, first: List<String>, opened: MutableList<String> = mutableListOf()): () -> List<String> {
		val apps = names.map(::app)
		var favorites by mutableStateOf(first)
		compose.setContent {
			back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
			HomeScreen(HomeState(apps, favorites), HomeActions({ opened += it.name }, {}, {}, {}, { favorites = it }))
		}
		compose.waitForIdle()
		return { favorites }
	}

	private fun press(keys: List<Key>) = keys.forEach { key ->
		compose.onRoot().performKeyInput {
			advanceEventTime(Measure.HOLD_GAP_MS + 100)
			pressKey(key)
		}
		compose.waitForIdle()
	}

	private fun hold(key: Key) {
		compose.onRoot().performKeyInput {
			keyDown(key)
			advanceEventTime(HELD_MS)
			keyUp(key)
		}
		compose.waitForIdle()
	}

	private val names = listOf("Arte", "Iris", "Kodi", "Twitch")

	@Test
	fun `behind the plus, each OK adds or takes off, and opens nothing`() {
		val opened = mutableListOf<String>()
		val favorites = showKeeping(names, listOf("Iris"), opened)
		// the first that is no favorite has the focus
		press(listOf(Key.DirectionRight, Key.DirectionCenter, Key.DirectionCenter))
		assertEquals(listOf("Iris", "Arte"), favorites())
		press(listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionCenter))
		assertEquals(listOf("Iris", "Arte", "Kodi"), favorites())
		press(listOf(Key.DirectionCenter))
		assertEquals(listOf("Iris", "Arte"), favorites())
		assertEquals(emptyList(), opened)
	}

	@Test
	fun `choosing, Back is the home again, on the plus`() {
		val favorites = showKeeping(names, listOf("Iris"))
		press(listOf(Key.DirectionRight, Key.DirectionCenter))
		// up stays in the rows: nothing ends the choice without a word
		press(listOf(Key.DirectionUp, Key.DirectionCenter))
		assertEquals(listOf("Iris", "Arte"), favorites())
		compose.runOnUiThread { back.onBackPressed() }
		compose.waitForIdle()
		assertHidden("Twitch")
		compose.onNodeWithTag(PLUS_TAG, useUnmergedTree = true).assertIsFocused()
	}

	@Test
	fun `choosing, a held OK counts once`() {
		val favorites = showKeeping(names, listOf("Iris"))
		press(listOf(Key.DirectionRight, Key.DirectionCenter))
		hold(Key.DirectionCenter)
		assertEquals(listOf("Iris", "Arte"), favorites())
	}

	@Test
	fun `a held OK then an OK moves a favorite, the arrows carry it`() {
		val favorites = showKeeping(names, names)
		hold(Key.DirectionCenter)
		press(listOf(Key.DirectionCenter, Key.DirectionRight, Key.DirectionRight, Key.DirectionLeft, Key.DirectionCenter))
		assertEquals(listOf("Iris", "Arte", "Kodi", "Twitch"), favorites())
	}

	/** A slow box: the arrow held repeats before the screen is drawn again. */
	@Test
	fun `two moves within one image both count`() {
		val favorites = showKeeping(names, names)
		hold(Key.DirectionCenter)
		press(listOf(Key.DirectionCenter))
		compose.mainClock.autoAdvance = false
		compose.onRoot().performKeyInput {
			advanceEventTime(Measure.HOLD_GAP_MS + 100)
			repeat(2) {
				keyDown(Key.DirectionRight)
				keyUp(Key.DirectionRight)
			}
		}
		assertEquals(listOf("Iris", "Kodi", "Arte", "Twitch"), favorites())
	}

	/** Past the edge of the screen, the one carried is still in sight. */
	@Test
	fun `carried to the end of a long row, a favorite stays in sight`() {
		val many = (1..10).map { "App $it" }
		val favorites = showKeeping(many, many)
		hold(Key.DirectionCenter)
		press(listOf(Key.DirectionCenter))
		repeat(9) { press(listOf(Key.DirectionRight)) }
		assertEquals("App 1", favorites().last())
		still("App 1").assertIsDisplayed()
	}

	@Test
	fun `taken off the home, a favorite leaves the focus to the next one`() {
		val opened = mutableListOf<String>()
		val favorites = showKeeping(names, listOf("Arte", "Iris"), opened)
		hold(Key.DirectionCenter)
		press(listOf(Key.DirectionDown, Key.DirectionCenter))
		assertEquals(listOf("Iris"), favorites())
		press(listOf(Key.DirectionCenter))
		assertEquals(listOf("Iris"), opened)
	}

	@Test
	fun `no favorite yet, the plus has the focus`() {
		showKeeping(names, emptyList())
		compose.onNodeWithTag(PLUS_TAG, useUnmergedTree = true).assertIsFocused()
	}

	/** The apps' page kept ready behind takes neither the focus nor the arrows of the home. */
	@Test
	fun `the page made ahead stays out of the way`() {
		val opened = mutableListOf<String>()
		showKeeping(names, listOf("Iris"), opened)
		compose.mainClock.advanceTimeBy(Measure.WARM_AFTER_MS + 100)
		compose.waitForIdle()
		assertHidden("Twitch")
		press(listOf(Key.DirectionCenter))
		assertEquals(listOf("Iris"), opened)
		press(listOf(Key.DirectionUp, Key.DirectionRight))
		compose.onNodeWithText("Twitch").assertIsDisplayed()
		compose.onNodeWithText("Applications").assertIsFocused()
	}
}
