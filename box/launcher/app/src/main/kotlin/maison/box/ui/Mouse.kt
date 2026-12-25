package maison.box.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/*
 * A TV with a mouse and no remote: tv-material's Surface answers the D-pad's OK alone, so the
 * pointer says what the remote would. Hover is the focus, a click is OK, a right click or a held
 * one is the long OK; a right click nothing took is Back (HomeScreen).
 */

/** On one element: the focus follows the pointer in, a click is [click], a right or held one [options]. */
internal fun Modifier.mouse(focus: FocusRequester, click: State<() -> Unit>, options: State<(() -> Unit)?>) = this
	.focusRequester(focus)
	.pointerInput(Unit) {
		awaitPointerEventScope {
			while (true) {
				if (awaitPointerEvent().type == PointerEventType.Enter) focus.requestFocus()
			}
		}
	}
	.pointerInput(Unit) {
		awaitEachGesture {
			val down = awaitFirstDown()
			if (currentEvent.buttons.isSecondaryPressed) {
				// nothing to offer: left to the home, where it is Back
				val offered = options.value ?: return@awaitEachGesture
				down.consume()
				focus.requestFocus()
				offered()
				return@awaitEachGesture
			}
			down.consume()
			focus.requestFocus()
			var held = true
			val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
				waitForUpOrCancellation().also { held = false }
			}
			when {
				up != null -> {
					up.consume()
					click.value()
				}
				// held long: the long OK when there is one, else a slow click
				held -> options.value?.let { offered ->
					offered()
					waitForUpOrCancellation()?.consume()
				} ?: waitForUpOrCancellation()?.let {
					it.consume()
					click.value()
				}
			}
		}
	}

internal val PointerEvent.isRightPress get() = type == PointerEventType.Press && buttons.isSecondaryPressed

/** Every event, before the elements see it: [onEvent] may consume it (a press that only wakes). */
internal fun Modifier.everyPointer(onEvent: (PointerEvent) -> Unit) = pointerInput(Unit) {
	awaitPointerEventScope {
		while (true) onEvent(awaitPointerEvent(PointerEventPass.Initial))
	}
}

/** A right click no element took, after they all saw it. */
internal fun Modifier.rightClickLeft(onRightClick: () -> Unit) = pointerInput(Unit) {
	awaitPointerEventScope {
		while (true) {
			val event = awaitPointerEvent()
			if (event.isRightPress && event.changes.none { it.isConsumed }) {
				event.changes.forEach { it.consume() }
				onRightClick()
			}
		}
	}
}
