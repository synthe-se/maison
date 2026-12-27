package maison.box.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import kotlinx.coroutines.launch

// No bounce: an arrow held turns them around in flight, without a stop. In at once, out softly.
private val arriving = spring(stiffness = Measure.FOCUS_IN, visibilityThreshold = 0.001f)
private val leaving = spring(stiffness = Measure.FOCUS_OUT, visibilityThreshold = 0.001f)

/** Faded as it is drawn: no composition at each image, and no full layer apart for the GPU to blend. */
internal fun Modifier.faded(alpha: () -> Float) = graphicsLayer {
	this.alpha = alpha()
	compositingStrategy = CompositingStrategy.ModulateAlpha
}

internal val KeyEvent.isOk get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** One element's focus: how lit and how grown it is, and what an OK does, the remote's or the mouse's. */
@Stable
internal class FocusLight {
	var isFocused by mutableStateOf(false)
	val lit = Animatable(0f)
	val grown = Animatable(1f)
	var onClick: () -> Unit = {}
	var onLongClick: (() -> Unit)? = null
}

/**
 * Iris's one focus treatment: the ring, an optional scale, the focused fill, a long OK when there is
 * one; the same with a mouse (Mouse.kt). One node on the foundation does it all, asleep until the
 * focus comes: a box's small processor pays for each tile made. What moves is read as it is drawn;
 * [content] is given the way to ask for the focus, so only what changes with it composes.
 */
@Composable
internal fun FocusSurface(
	onClick: () -> Unit,
	shape: Shape,
	modifier: Modifier = Modifier,
	onLongClick: (() -> Unit)? = null,
	rest: Color = Color.Transparent,
	focused: Color = Palette.ink,
	scale: Float = 1f,
	content: @Composable BoxScope.(focused: () -> Boolean) -> Unit,
) {
	val light = remember { FocusLight() }
	val requester = remember { FocusRequester() }
	val asked = remember { { light.isFocused } }
	Box(
		modifier
			.graphicsLayer {
				scaleX = light.grown.value
				scaleY = light.grown.value
			}
			.focusRequester(requester)
			.mouse(requester, light)
			.then(FocusLook(light, shape, rest, focused, scale, onClick, onLongClick))
			.focusable(),
		contentAlignment = Alignment.Center,
	) { content(asked) }
}

private data class FocusLook(
	val light: FocusLight,
	val shape: Shape,
	val rest: Color,
	val focused: Color,
	val scale: Float,
	val onClick: () -> Unit,
	val onLongClick: (() -> Unit)?,
) : ModifierNodeElement<FocusLookNode>() {
	override fun create() = FocusLookNode(this)

	override fun update(node: FocusLookNode) = node.show(this)
}

private class FocusLookNode(private var look: FocusLook) :
	Modifier.Node(),
	FocusEventModifierNode,
	KeyInputModifierNode,
	DrawModifierNode,
	SemanticsModifierNode {
	/** OK went down here: one begun elsewhere, the focus coming while it is held, is no click of this one. */
	private var pressed = false
	private var drawnSize = Size.Unspecified
	private var fill: Outline? = null
	private var ring: Outline? = null

	private val light get() = look.light

	override fun onAttach() = answer()

	fun show(next: FocusLook) {
		val last = look
		look = next
		answer()
		if (next.shape != last.shape) drawnSize = Size.Unspecified
		if (next.scale != last.scale && light.isFocused) grow()
		invalidateDraw()
	}

	private fun answer() {
		light.onClick = look.onClick
		light.onLongClick = look.onLongClick
	}

	override fun onFocusEvent(focusState: FocusState) {
		if (focusState.isFocused == light.isFocused) return
		light.isFocused = focusState.isFocused
		pressed = false
		val to = if (light.isFocused) 1f else 0f
		coroutineScope.launch { light.lit.animateTo(to, if (to > 0f) arriving else leaving) }
		grow()
	}

	private fun grow() {
		val to = if (light.isFocused) look.scale else 1f
		if (light.grown.targetValue != to) coroutineScope.launch { light.grown.animateTo(to, if (to > 1f) arriving else leaving) }
	}

	override fun onPreKeyEvent(event: KeyEvent) = false

	/** OK let go is a click; held, the long one at its first repeat, and its release is then nothing. */
	override fun onKeyEvent(event: KeyEvent): Boolean {
		if (!event.isOk) return false
		val long = light.onLongClick
		when {
			event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 -> pressed = true
			!pressed -> Unit
			event.type == KeyEventType.KeyUp -> {
				pressed = false
				light.onClick()
			}
			long != null -> {
				pressed = false
				long()
			}
		}
		return true
	}

	override fun ContentDrawScope.draw() {
		val width = Measure.ring.toPx()
		val inset = Measure.ringOffset.toPx() + width / 2f
		if (size != drawnSize) {
			drawnSize = size
			fill = look.shape.createOutline(size, layoutDirection, this)
			ring = look.shape.createOutline(Size(size.width + inset * 2, size.height + inset * 2), layoutDirection, this)
		}
		val ground = if (light.isFocused) look.focused else look.rest
		if (ground.alpha > 0f) fill?.let { drawOutline(it, ground) }
		drawContent()
		val lit = light.lit.value.coerceIn(0f, 1f)
		if (lit > 0f) ring?.let { translate(-inset, -inset) { drawOutline(it, Palette.accent, alpha = lit, style = Stroke(width)) } }
	}

	override val shouldMergeDescendantSemantics get() = true

	override fun SemanticsPropertyReceiver.applySemantics() {
		role = Role.Button
		onClick {
			light.onClick()
			true
		}
		light.onLongClick?.let {
			onLongClick {
				it()
				true
			}
		}
	}
}
