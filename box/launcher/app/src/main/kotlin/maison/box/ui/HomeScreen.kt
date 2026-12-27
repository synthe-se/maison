package maison.box.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import maison.box.HomeState
import maison.box.R

private const val PAGE_RISE = 24

/**
 * The home, Iris's language over Google's mechanics: a home of favorites and an Applications page of
 * every TV app, a long OK on any of them for its options; the + chooses the favorites there, one OK
 * each. On the home, the day's picture, the time and what Maison says of the house while it is online.
 * Each text sits on a scrim that holds its contrast over any picture (Contrast.kt, tested). No feed, no
 * recommendation, no service.
 */
@Composable
internal fun HomeScreen(state: HomeState, actions: HomeActions) {
	val nav = remember { HomeNav(actions) }
	SideEffect { nav.follow(state, actions) }
	val firstTile = state.favorites.firstOrNull() ?: PLUS_TAG.takeIf { state.apps.isNotEmpty() }
	LaunchedEffect(firstTile) { nav.begin(firstTile) }
	// counted only while the home is looked at: back from a film, it is awake
	val lifecycle = LocalLifecycleOwner.current.lifecycle
	LaunchedEffect(lifecycle, nav.canRest) {
		lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
			nav.wake()
			if (nav.canRest) {
				nav.stirred.collectLatest {
					delay(Measure.REST_AFTER_MS)
					nav.rest()
				}
			}
		}
	}
	// everything but the time goes slowly as the home rests, and is back at once
	val chromeState = animateFloatAsState(
		if (nav.resting) 0f else 1f,
		tween(if (nav.resting) Measure.REST_FADE_MS else Measure.WAKE_MS),
		label = "chrome",
	)
	val chrome = remember { { chromeState.value } }
	BackHandler { nav.back() }

	Box(
		Modifier
			.fillMaxSize()
			.onPreviewKeyEvent(nav::swallows)
			.everyPointer(nav::see)
			.rightClickLeft(nav::back),
	) {
		BackdropLayer(state.wallpaper, nav.page == Page.APPS, chrome)
		// Rows and grids run edge to edge, their content padded to the margin: inside the margin
		// they would cut the focus ring and the grown card of their first tile.
		Column(Modifier.fillMaxSize().padding(vertical = Measure.safeY)) {
			Head(nav, state.settingsName, chrome)
			Box(Modifier.weight(1f).fillMaxWidth()) {
				PageSlot(nav.page == Page.HOME, atFirst = true) { HomePage(state, nav, chrome) }
				val made = madeAhead(state.apps.size)
				if (made > 0 || nav.page == Page.APPS) {
					PageSlot(nav.page == Page.APPS, atFirst = false) {
						AppsPage(if (nav.page == Page.APPS) state.apps else state.apps.take(made), state.favorites, nav)
					}
				}
			}
			Foot(nav, state.credit, chrome)
		}
		Options(nav, state.favorites)
	}
}

/**
 * How many tiles of the apps' page are made while it hides: none until the home has come up, then one
 * an image, so that no image is late for a page nobody asked for yet.
 */
@Composable
private fun madeAhead(apps: Int): Int {
	var made by remember { mutableIntStateOf(0) }
	LaunchedEffect(apps) {
		if (made == 0) delay(Measure.WARM_AFTER_MS)
		while (made < apps) withFrameNanos { made++ }
	}
	return made
}

/**
 * A page, made once and kept: the other one is measured but not placed, so not drawn, not reached by
 * the arrows nor the pointer. It fades in and rises as it is placed; the one it replaces is gone at once.
 */
@Composable
private fun PageSlot(current: Boolean, atFirst: Boolean, content: @Composable () -> Unit) {
	val shown = remember { Animatable(if (atFirst) 1f else 0f) }
	LaunchedEffect(current) {
		if (current) shown.animateTo(1f, tween(Measure.PAGE_MS, easing = LinearOutSlowInEasing)) else shown.snapTo(0f)
	}
	Box(
		Modifier.fillMaxSize().layout { measurable, constraints ->
			val page = measurable.measure(constraints)
			layout(page.width, page.height) {
				if (current) {
					page.placeWithLayer(0, 0) {
						alpha = shown.value
						translationY = (1 - shown.value) * page.height / PAGE_RISE
						compositingStrategy = CompositingStrategy.ModulateAlpha
					}
				}
			}
		},
	) { content() }
}

@Composable
private fun Head(nav: HomeNav, settingsName: String, chrome: () -> Float) {
	Row(
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier.fillMaxWidth().padding(horizontal = Measure.safeX).faded(chrome),
	) {
		PageTab(stringResource(R.string.tab_home), nav.page == Page.HOME, nav.homeTab) { nav.show(Page.HOME) }
		PageTab(stringResource(R.string.tab_apps), nav.page == Page.APPS, nav.appsTab) { nav.show(Page.APPS) }
		Spacer(Modifier.weight(1f))
		FocusSurface(
			onClick = nav::settings,
			shape = CircleShape,
			rest = Palette.pill,
			modifier = Modifier.onFocusChanged { if (it.isFocused) nav.offTiles() },
		) { focused -> PillWords(settingsName) { if (focused()) Palette.ground else Palette.ink } }
	}
}

/** A tab: its page shows as the focus lands on it, as Google's and Iris's do. */
@Composable
private fun PageTab(words: String, current: Boolean, requester: FocusRequester, onFocus: () -> Unit) {
	FocusSurface(
		onClick = onFocus,
		shape = CircleShape,
		rest = if (current) Palette.wash else Color.Transparent,
		modifier = Modifier
			.padding(end = Measure.s)
			.focusRequester(requester)
			.onFocusChanged { if (it.isFocused) onFocus() },
	) { focused ->
		PillWords(words) { if (focused()) Palette.ground else if (current) Palette.accent else Palette.ink }
	}
}

@Composable
private fun PillWords(words: String, color: () -> Color) {
	Box(Modifier.heightIn(min = Measure.pill).padding(horizontal = Measure.l), contentAlignment = Alignment.Center) {
		Text(words, style = Type.control, color = color())
	}
}

@Composable
private fun Foot(nav: HomeNav, credit: String?, chrome: () -> Float) {
	Row(
		Modifier.fillMaxWidth().padding(horizontal = Measure.safeX).padding(top = Measure.xs).heightIn(min = Measure.xl).faded(chrome),
		verticalAlignment = Alignment.CenterVertically,
	) {
		when {
			nav.moving != null -> Hint(if (nav.pointing) R.string.hint_move_mouse else R.string.hint_move)
			nav.choosing -> Hint(if (nav.pointing) R.string.hint_choose_mouse else R.string.hint_choose)
			nav.hinted -> KeyHint(nav.pointing)
		}
		Spacer(Modifier.weight(1f))
		if (nav.page == Page.HOME && credit != null) {
			Text(credit, style = Type.control, color = Palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
	}
}

@Composable
private fun Hint(words: Int) = Text(stringResource(words), style = Type.control, color = Palette.ink)

/** Iris's key cap and its words: a long OK is found by no one who is not told; nor a right click. */
@Composable
private fun KeyHint(pointing: Boolean) {
	Text(
		stringResource(if (pointing) R.string.hint_hold_mouse else R.string.hint_hold),
		style = Type.key,
		color = Palette.ink,
		modifier = Modifier
			.border(Measure.hairline, Palette.ink, RoundedCornerShape(Measure.radiusKey))
			.padding(horizontal = Measure.s, vertical = Measure.xs),
	)
	Spacer(Modifier.padding(start = Measure.s))
	Hint(R.string.hint_options)
}

/** The options' panel, sliding over the home's edge. */
@Composable
private fun Options(nav: HomeNav, favorites: List<String>) {
	Box(Modifier.fillMaxSize()) {
		// a click beside the options closes them, as Back does; nothing behind takes it
		if (nav.sheet != null) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { nav.back() } })
		AnimatedVisibility(
			visible = nav.sheet != null,
			modifier = Modifier.align(Alignment.CenterEnd),
			enter = slideInHorizontally(tween(Measure.SHEET_MS, easing = LinearOutSlowInEasing)) { it },
			exit = slideOutHorizontally(tween(Measure.SHEET_MS, easing = FastOutLinearInEasing)) { it },
		) {
			// as it opened, kept while it slides away: a choice made does not change its words
			val app = remember { nav.sheet }
			if (app != null) Sheet(app, remember { app.packageName in favorites }, nav)
		}
	}
}
