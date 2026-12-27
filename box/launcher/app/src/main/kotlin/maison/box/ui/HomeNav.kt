package maison.box.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import kotlinx.coroutines.flow.MutableStateFlow
import maison.box.BoxApp
import maison.box.HomeState
import maison.box.besides
import maison.box.moved
import maison.box.toggled

/** A moving pointer keeps the home awake, counted once a second at most. */
private const val POINTER_TICK_MS = 1_000L
private const val LONG_AGO = Long.MIN_VALUE / 2
internal const val PLUS_TAG = "plus"

internal enum class Page { HOME, APPS }

/** What leaves the screen: the system's, Activity's to do. */
internal class HomeActions(
	val open: (BoxApp) -> Unit,
	val settings: () -> Unit,
	val details: (BoxApp) -> Unit,
	val uninstall: (BoxApp) -> Unit,
	val favor: (List<String>) -> Unit,
)

/**
 * Where the focus is asked to go, on which page: a new one each time, even for the same tile. Met once
 * only: a tile that scrolls away and back is made anew, and must not take the focus again.
 */
internal class Wish(val on: Page, val name: String?) {
	private var met = false

	fun grant(requester: FocusRequester) {
		if (!met) met = requester.requestFocus()
	}

	/** This wish for the one it names, none for the others: a new one composes no tile but its own. */
	fun of(page: Page, name: String) = takeIf { on == page && this.name == name }
}

/**
 * Where the home is and what its keys, its remote's or its mouse's, do there. What the screen shows of
 * it is state; what only the next key asks is not: a key composes nothing by itself.
 */
@Stable
internal class HomeNav(private var actions: HomeActions) {
	private var state = HomeState()

	var page by mutableStateOf(Page.HOME)
		private set
	var sheet by mutableStateOf<BoxApp?>(null)
		private set
	/** The favorite the arrows carry. */
	var moving by mutableStateOf<String?>(null)
		private set
	/** On the apps' page, each OK adds a favorite or takes it off. */
	var choosing by mutableStateOf(false)
		private set
	var wish by mutableStateOf(Wish(Page.HOME, null))
		private set
	/** On a tile: the long OK is worth telling. */
	var hinted by mutableStateOf(true)
		private set
	/** The mouse in hand, not the remote: the hints say so. */
	var pointing by mutableStateOf(false)
		private set
	var resting by mutableStateOf(false)
		private set

	val homeTab = FocusRequester()
	val appsTab = FocusRequester()

	/** Counts what keeps the home awake. */
	val stirred = MutableStateFlow(0L)

	/** Rest comes to the home alone, nothing open. */
	val canRest get() = page == Page.HOME && sheet == null && moving == null

	private val hold = OkHold()
	private var wakingKey = false
	private var pointerAt = LONG_AGO
	private var wokeAt = LONG_AGO
	private var swallowing = false

	/** What the home shows and can do, as last composed: where it is stays, whatever comes. */
	fun follow(state: HomeState, actions: HomeActions) {
		this.state = state
		this.actions = actions
	}

	fun rest() {
		resting = true
	}

	fun wake() {
		resting = false
	}

	/** The first tile takes the focus once the apps are known; after that, it stays where it is. */
	fun begin(first: String?) {
		if (wish.name == null && first != null) wish = Wish(Page.HOME, first)
	}

	fun show(tab: Page) {
		page = tab
		choosing = false
		hinted = false
	}

	fun onTile() {
		hinted = true
	}

	fun offTiles() {
		hinted = false
	}

	/** Back undoes what is open; on the home itself it does nothing: there is nowhere to go. */
	fun back() {
		when {
			sheet != null -> close()
			moving != null -> moving = null
			choosing -> {
				show(Page.HOME)
				// back on the +; none left once every app is a favorite
				wish = Wish(Page.HOME, if (state.apps.size > state.favorites.size) PLUS_TAG else state.favorites.lastOrNull())
			}
			page == Page.APPS -> homeTab.requestFocus()
		}
	}

	/** The +: every app, the focus on the first that is no favorite. */
	fun choose() {
		choosing = true
		page = Page.APPS
		wish = Wish(Page.APPS, state.apps.firstOrNull { it.packageName !in state.favorites }?.packageName)
	}

	/** OK or a click on a tile: opens it, chooses it, or puts down the one carried, there when it is another. */
	fun press(app: BoxApp) {
		val carried = moving
		when {
			choosing -> toggle(app)
			carried == null -> actions.open(app)
			else -> {
				val to = state.favorites.indexOf(app.packageName)
				if (carried != app.packageName && to >= 0) move(carried, to - state.favorites.indexOf(carried))
				moving = null
			}
		}
	}

	/** The long OK, or a right click: the options. Carrying, it puts down; choosing, the one is an OK, the other is done. */
	fun pressLong(app: BoxApp) {
		val byKey = hold.begin()
		when {
			choosing && byKey -> toggle(app)
			choosing -> back()
			moving == null -> sheet = app
			else -> moving = null
		}
	}

	fun carry(app: BoxApp, by: Int) = move(app.packageName, by)

	// The options' choices: each closes them, the focus back on their app.

	fun close() {
		wish = Wish(page, sheet?.packageName)
		sheet = null
	}

	fun startMove(app: BoxApp) {
		close()
		page = Page.HOME
		moving = app.packageName
		wish = Wish(Page.HOME, app.packageName)
	}

	fun toggleFromSheet(app: BoxApp) {
		close()
		// off the home, its neighbor has the focus; elsewhere it stays on the app
		if (page == Page.HOME) wish = Wish(Page.HOME, state.favorites.besides(app.packageName) ?: PLUS_TAG)
		toggle(app)
	}

	fun leave(app: BoxApp, by: HomeActions.(BoxApp) -> Unit) {
		close()
		actions.by(app)
	}

	fun settings() = actions.settings()

	private fun toggle(app: BoxApp) = favor(state.favorites.toggled(app.packageName))

	private fun move(name: String, by: Int) = favor(state.favorites.moved(name, by))

	/** Known here at once: on a slow box two keys come before the next image, and the second starts from the first's. */
	private fun favor(favorites: List<String>) {
		state = state.copy(favorites = favorites)
		actions.favor(favorites)
	}

	/** Every key, before the elements see it; whether they must not. The one that wakes only wakes, down and up. */
	fun swallows(event: KeyEvent): Boolean {
		val down = event.type == KeyEventType.KeyDown
		if (down) {
			stirred.value++
			pointing = false
		}
		val waking = resting || wakingKey
		if (down && resting) {
			resting = false
			wakingKey = true
		} else if (!down) {
			wakingKey = false
		}
		return hold.swallows(event.isOk, down, event.nativeKeyEvent.eventTime) || waking
	}

	/** Every pointer event: it wakes as a key does, and opens nothing while the home comes back. */
	fun see(event: PointerEvent) {
		val press = event.type == PointerEventType.Press
		val at = event.changes.firstOrNull()?.uptimeMillis ?: 0L
		if (press || at - pointerAt > POINTER_TICK_MS) {
			pointerAt = at
			stirred.value++
		}
		if (press) pointing = true
		if (resting) {
			resting = false
			wokeAt = at
		}
		if (press && at - wokeAt < Measure.WAKE_MS) swallowing = true
		if (swallowing) {
			event.changes.forEach { it.consume() }
			if (event.type == PointerEventType.Release) swallowing = false
		}
	}
}

/**
 * The OK held for the options only opens them: the rest of the hold (its repeats, its release, the whole
 * presses some remotes make of a held key) would be a click on the first option, which has the focus by then.
 */
internal class OkHold {
	private enum class Rest { NONE, HELD, SETTLING }

	private var rest = Rest.NONE
	private var isDown = false
	private var lastAt = 0L

	/** A long press was answered; whether an OK is what is held, not a mouse's button. */
	fun begin(): Boolean {
		if (isDown) rest = Rest.HELD
		return isDown
	}

	/** Whether this key is what is left of the hold. */
	fun swallows(isOk: Boolean, down: Boolean, at: Long): Boolean {
		if (!isOk) {
			if (down) rest = Rest.NONE
			return false
		}
		isDown = down
		val left = rest == Rest.HELD || (rest == Rest.SETTLING && at - lastAt < Measure.HOLD_GAP_MS)
		if (!left) rest = Rest.NONE else if (!down) rest = Rest.SETTLING
		lastAt = at
		return left
	}
}
