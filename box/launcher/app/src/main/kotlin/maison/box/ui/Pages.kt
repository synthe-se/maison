package maison.box.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import maison.box.BoxApp
import maison.box.HomeState
import maison.box.R

/** A screen of tiles kept made on each side, in the time images leave: an arrow held waits for none. */
@OptIn(ExperimentalFoundationApi::class)
private val nearby = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f)

/** The time, and the row of favorites. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomePage(state: HomeState, nav: HomeNav, chrome: () -> Float) {
	val apps = remember(state.apps, state.favorites) {
		val known = state.apps.associateBy { it.packageName }
		state.favorites.mapNotNull(known::get)
	}
	val list = rememberLazyListState()
	val wish = nav.wish
	// far along the row, a wished tile is not made yet: brought first, it takes the focus as it comes
	LaunchedEffect(wish, apps.size) {
		val at = if (wish.name == PLUS_TAG) apps.size else apps.indexOfFirst { it.packageName == wish.name }
		if (wish.on == Page.HOME && at >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == at }) list.scrollToItem(at)
	}
	// the one carried stays in sight: its focus does not change, so nothing else would follow it
	val carried = apps.indexOfFirst { it.packageName == nav.moving }
	LaunchedEffect(carried) { if (carried >= 0) list.keepInSight(carried) }
	Column(Modifier.fillMaxSize()) {
		Spacer(Modifier.weight(1f))
		HomeTime(state.house, nav.resting, chrome)
		Spacer(Modifier.weight(1f))
		LazyRow(
			state = list,
			cacheWindow = nearby,
			horizontalArrangement = Arrangement.spacedBy(Measure.row),
			contentPadding = PaddingValues(horizontal = Measure.safeX, vertical = Measure.m),
			verticalAlignment = Alignment.Top,
			modifier = Modifier.fillMaxWidth().focusRestorer().faded(chrome),
		) {
			itemsIndexed(apps, key = { _, app -> app.packageName }) { index, app ->
				val ways = if (index == carried) Ways(left = index > 0, right = index < apps.lastIndex) else null
				Tile(app, nav, wish.of(Page.HOME, app.packageName), nav.homeTab, Modifier.animateItem(), ways = ways)
			}
			if (state.apps.size > apps.size) item(key = PLUS_TAG) { Plus(nav, wish.of(Page.HOME, PLUS_TAG), Modifier.animateItem()) }
		}
	}
}

/** Scrolls by what the tile at [index] lacks to be whole on the screen, when it lacks any. */
private suspend fun LazyListState.keepInSight(index: Int) {
	val info = layoutInfo
	val step = info.visibleItemsInfo.firstOrNull()?.let { it.size + info.mainAxisItemSpacing } ?: return
	val start = (index - firstVisibleItemIndex) * step - firstVisibleItemScrollOffset
	val beyond = start + step - (info.viewportEndOffset - info.afterContentPadding)
	when {
		start < 0 -> animateScrollBy(start.toFloat())
		beyond > 0 -> animateScrollBy(beyond.toFloat())
	}
}

/** The way to choose the favorites: a small soft +, beside the stills, not one of them. */
@Composable
private fun Plus(nav: HomeNav, wish: Wish?, modifier: Modifier) {
	val words = stringResource(R.string.add_app)
	val requester = remember { FocusRequester() }
	if (wish != null) LaunchedEffect(wish) { wish.grant(requester) }
	Box(modifier.height(Measure.stillH), contentAlignment = Alignment.Center) {
		FocusSurface(
			onClick = nav::choose,
			shape = CircleShape,
			modifier = Modifier
				.size(Measure.plus)
				.testTag(PLUS_TAG)
				.semantics { contentDescription = words }
				.focusRequester(requester)
				.focusProperties {
					up = nav.homeTab
					// the end of the row: an arrow held stops here, not up in the settings
					right = FocusRequester.Cancel
				}
				.onFocusChanged { if (it.isFocused) nav.offTiles() },
		) { focused ->
			Image(
				painterResource(R.drawable.ic_plus),
				null,
				Modifier.size(Measure.xl),
				colorFilter = ColorFilter.tint(if (focused()) Palette.ground else Palette.muted),
			)
		}
	}
}

/** Every app, in rows: up leaves for the tab from the first row only, and goes up a row from the others. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppsPage(apps: List<BoxApp>, favorites: List<String>, nav: HomeNav) {
	val grid = rememberLazyGridState()
	val wish = nav.wish
	LaunchedEffect(wish) {
		val at = apps.indexOfFirst { it.packageName == wish.name }
		if (wish.on == Page.APPS && at >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == at }) grid.scrollToItem(at)
	}
	// choosing, up stops at the first row: the tab would end it without a word
	val above = if (nav.choosing) FocusRequester.Cancel else nav.appsTab
	LazyVerticalGrid(
		state = grid,
		cacheWindow = nearby,
		columns = GridCells.Fixed(Measure.COLUMNS),
		horizontalArrangement = Arrangement.spacedBy(Measure.row),
		verticalArrangement = Arrangement.spacedBy(Measure.row),
		contentPadding = PaddingValues(horizontal = Measure.safeX, vertical = Measure.xl),
		modifier = Modifier.fillMaxSize().focusRestorer(),
	) {
		itemsIndexed(apps, key = { _, app -> app.packageName }) { index, app ->
			val mark = when {
				app.packageName in favorites -> Mark.FAVORITE
				nav.choosing -> Mark.OFFERED
				else -> null
			}
			val up = if (index < Measure.COLUMNS) above else FocusRequester.Default
			Tile(app, nav, wish.of(Page.APPS, app.packageName), up, mark = mark)
		}
	}
}
