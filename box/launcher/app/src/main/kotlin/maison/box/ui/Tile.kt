package maison.box.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import maison.box.BoxApp
import maison.box.R

private val stillShape = RoundedCornerShape(Measure.radiusCard)
private val inkTint = ColorFilter.tint(Palette.ink)
private val groundTint = ColorFilter.tint(Palette.ground)

/** What a still of the apps' page says of itself: a favorite, or one an OK would make so. */
internal enum class Mark { FAVORITE, OFFERED }

/** The ways a carried favorite can still go. */
internal data class Ways(val left: Boolean, val right: Boolean)

/** A still and its name. Carried ([ways]), left and right move it; OK or Back put it down. */
@Composable
internal fun Tile(
	app: BoxApp,
	nav: HomeNav,
	wish: Wish?,
	up: FocusRequester,
	modifier: Modifier = Modifier,
	mark: Mark? = null,
	ways: Ways? = null,
) {
	val requester = remember { FocusRequester() }
	if (wish != null) LaunchedEffect(wish) { wish.grant(requester) }
	Column(modifier.zIndex(if (ways != null) 1f else 0f).width(Measure.stillW)) {
		FocusSurface(
			onClick = { nav.press(app) },
			onLongClick = { nav.pressLong(app) },
			shape = stillShape,
			focused = Color.Transparent,
			scale = if (ways != null) Measure.MOVE_SCALE else Measure.CARD_SCALE,
			modifier = Modifier
				.fillMaxWidth()
				.height(Measure.stillH)
				.focusRequester(requester)
				.focusProperties { this.up = up }
				.onFocusChanged { if (it.isFocused) nav.onTile() }
				.then(if (ways != null) Modifier.onPreviewKeyEvent { carried(it) { by -> nav.carry(app, by) } } else Modifier),
		) {
			// its card, corners and hairline are in it (BoxApps): one picture to draw
			Image(app.picture, app.name, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
			when (mark) {
				Mark.FAVORITE -> {
					val said = stringResource(R.string.on_home)
					Badge(R.drawable.ic_check, true, Modifier.align(Alignment.TopEnd).semantics { stateDescription = said })
				}
				Mark.OFFERED -> Badge(R.drawable.ic_plus, false, Modifier.align(Alignment.TopEnd))
				null -> Unit
			}
			if (ways?.left == true) Badge(R.drawable.ic_chevron, true, Modifier.align(Alignment.CenterStart).graphicsLayer { scaleX = -1f })
			if (ways?.right == true) Badge(R.drawable.ic_chevron, true, Modifier.align(Alignment.CenterEnd))
		}
		Text(
			app.name,
			style = Type.name,
			color = Palette.ink,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.padding(top = Measure.l),
		)
	}
}

/** The arrows of a carried tile: left and right move it, none leaves it. */
private fun carried(event: KeyEvent, move: (Int) -> Unit): Boolean {
	val by = when (event.key) {
		Key.DirectionLeft -> -1
		Key.DirectionRight -> 1
		Key.DirectionUp, Key.DirectionDown -> 0
		else -> return false
	}
	if (event.type == KeyEventType.KeyDown && by != 0) move(by)
	return true
}

/** A mark on a still: a favorite, one that can be, the ways it can move. */
@Composable
private fun Badge(icon: Int, strong: Boolean, modifier: Modifier) {
	Box(
		modifier.padding(Measure.s).size(Measure.badge).background(if (strong) Palette.accent else Palette.pill, CircleShape),
		contentAlignment = Alignment.Center,
	) {
		Image(painterResource(icon), null, Modifier.size(Measure.badgeIcon), colorFilter = if (strong) groundTint else inkTint)
	}
}
