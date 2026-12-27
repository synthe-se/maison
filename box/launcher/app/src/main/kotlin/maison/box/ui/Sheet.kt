package maison.box.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Text
import maison.box.BoxApp
import maison.box.R

/** Google's long OK: a side panel of what can be done with this app; the focus stays in it until it closes. */
@Composable
internal fun Sheet(app: BoxApp, favorite: Boolean, nav: HomeNav) {
	val first = remember { FocusRequester() }
	LaunchedEffect(Unit) { first.requestFocus() }
	// closing, it still shows for a moment: nothing more to choose
	val choice = { act: HomeNav.(BoxApp) -> Unit -> { if (nav.sheet === app) nav.act(app) } }
	Column(
		Modifier
			.width(Measure.sheet)
			.fillMaxHeight()
			.background(Palette.ground)
			.padding(horizontal = Measure.xl, vertical = Measure.safeY)
			.focusProperties { onExit = { if (nav.sheet != null) cancelFocusChange() } }
			.focusGroup(),
		verticalArrangement = Arrangement.spacedBy(Measure.s),
	) {
		Text(app.name, style = Type.sheet, color = Palette.ink, modifier = Modifier.padding(bottom = Measure.l))
		// first what no short OK does: a held OK then an OK adds a favorite, or moves one
		if (favorite) {
			Option(R.string.sheet_move, choice { startMove(it) }, Modifier.focusRequester(first))
			Option(R.string.sheet_remove, choice { toggleFromSheet(it) })
		} else {
			Option(R.string.sheet_add, choice { toggleFromSheet(it) }, Modifier.focusRequester(first))
		}
		Option(R.string.sheet_open, choice { leave(it) { app -> open(app) } })
		Option(R.string.sheet_info, choice { leave(it) { app -> details(app) } })
		if (!app.system) Option(R.string.sheet_uninstall, choice { leave(it) { app -> uninstall(app) } })
	}
}

@Composable
private fun Option(words: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
	FocusSurface(onClick = onClick, shape = RoundedCornerShape(Measure.radiusCard), modifier = modifier.fillMaxWidth()) { focused ->
		Box(Modifier.fillMaxWidth().heightIn(min = Measure.option).padding(horizontal = Measure.l), contentAlignment = Alignment.CenterStart) {
			Text(stringResource(words), style = Type.control, color = if (focused()) Palette.ground else Palette.ink)
		}
	}
}
