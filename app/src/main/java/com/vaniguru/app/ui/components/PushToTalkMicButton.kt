package com.vaniguru.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.main.MicState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawBehind
import com.vaniguru.app.ui.theme.VaniGuruTheme
import com.vaniguru.app.ui.theme.VgColors
import kotlin.math.PI
import kotlin.math.sin

const val MIC_BUTTON_TEST_TAG = "mic_button"

/** A press held at least this long is hold-to-talk; anything shorter is a tap (KRD §6). */
const val MIC_HOLD_THRESHOLD_MS = 400L

/** How far the amplitude ring may draw outside the button. Callers keep this much clear space. */
val MicRingOverflow = 12.dp

private val MicButtonSize = 96.dp

/** The mic's touch target: larger than its 96 dp disc (§4.1). */
private val MicHitArea = 120.dp

/** Level at which the ring starts to move: a quiet room. */
private const val RING_FLOOR_DB = 35f

/** Level at which the ring is fully extended: loud, close speech. */
private const val RING_CEILING_DB = 80f

/** True when a press of [heldMs] counts as hold-to-talk, so its release must end listening. */
internal fun isHoldRelease(heldMs: Long): Boolean = heldMs >= MIC_HOLD_THRESHOLD_MS

/** Maps a mic level in dB (roughly 0..90) to a 0..1 ring extension. NaN counts as silence. */
internal fun micRingFraction(levelDb: Float): Float {
    if (levelDb.isNaN()) return 0f
    return ((levelDb - RING_FLOOR_DB) / (RING_CEILING_DB - RING_FLOOR_DB)).coerceIn(0f, 1f)
}

/**
 * The 96 dp mic with a 120 dp hit area (docs/REVAMP_SPEC.md §4.1, §4.2).
 *
 * One accent ([VgColors.Primary]); the state shows as icon, badge, ring motion and the label
 * beside it, never by hue alone. The level ring is drawn in `drawBehind` from animated State, so
 * level changes redraw without recomposing.
 *
 * Gesture: pointer down calls [onPressed]. Pointer up after [MIC_HOLD_THRESHOLD_MS] or more calls
 * [onReleased] (hold-to-talk); a shorter press is a tap and nothing more is sent, so listening
 * runs until the next tap or the silence timeout. A gesture the system cancels also calls
 * [onReleased], so hold-to-talk can never be left stuck open. Long-press stays hold-to-talk on the
 * mic (spec conventions). Accessibility services activate it through the click action (a tap).
 *
 * @param stateLabel the visible status label, announced as the button's state.
 * @param pulseKey when it changes to a non-null value the mic pulses once (first Main entry, §3.2).
 */
@Composable
fun PushToTalkMicButton(
    micState: MicState,
    inputLevelDb: Float,
    stateLabel: String,
    contentDescription: String,
    onPressed: () -> Unit,
    onReleased: () -> Unit,
    modifier: Modifier = Modifier,
    pulseKey: Any? = null,
) {
    val currentOnPressed by rememberUpdatedState(onPressed)
    val currentOnReleased by rememberUpdatedState(onReleased)
    var pressed by remember { mutableStateOf(false) }

    val listening = micState == MicState.LISTENING
    val outline = micState == MicState.WARMING || micState == MicState.DENIED
    val busy = micState == MicState.TRANSCRIBING || micState == MicState.THINKING || micState == MicState.WARMING

    val ringLevel = animateFloatAsState(
        targetValue = if (listening) micRingFraction(inputLevelDb) else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "micRingLevel",
    )
    val pressScale = animateFloatAsState(targetValue = if (pressed) 0.94f else 1f, label = "micPressScale")
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(pulseKey) {
        if (pulseKey != null) {
            pulse.animateTo(1.06f, tween(300))
            pulse.animateTo(1f, tween(300))
        }
    }
    val busyPhase: State<Float>? = if (busy) rememberBusyPhase() else null
    val clickLabel = if (listening) "Sunna band karein" else "Bolna shuru karein"

    Box(
        modifier = modifier
            .size(MicHitArea)
            .testTag(MIC_BUTTON_TEST_TAG)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                this.contentDescription = contentDescription
                stateDescription = stateLabel
                onClick(label = clickLabel) {
                    currentOnPressed()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pressed = true
                    try {
                        currentOnPressed()
                        val heldMs = awaitReleaseHeldMillis(down)
                        if (heldMs == null || isHoldRelease(heldMs)) currentOnReleased()
                    } finally {
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(MicButtonSize)
                .graphicsLayer {
                    val scale = pressScale.value * pulse.value
                    scaleX = scale
                    scaleY = scale
                }
                .drawBehind {
                    val radius = size.minDimension / 2f
                    when {
                        listening -> drawAmplitudeRing(radius, VgColors.Primary, ringLevel.value)
                        busyPhase != null -> drawThinkingArc(radius, VgColors.Primary, busyPhase.value)
                    }
                    if (outline) {
                        drawCircle(VgColors.Primary, radius = radius - 1.dp.toPx(), style = Stroke(width = 2.dp.toPx()))
                    } else {
                        drawCircle(VgColors.Primary, radius = radius)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val glyph = when (micState) {
                MicState.DENIED -> MainIcons.MicOff
                MicState.TRANSCRIBING, MicState.THINKING -> MainIcons.GraphicEq
                else -> StartIcons.Mic
            }
            Icon(
                glyph,
                contentDescription = null,
                tint = if (outline) VgColors.Primary else VgColors.OnPrimary,
                modifier = Modifier.size(44.dp),
            )
            val badge = when (micState) {
                MicState.SPEAKING -> MainIcons.Stop
                MicState.FOLLOW_UP -> MainIcons.Help
                else -> null
            }
            if (badge != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(30.dp)
                        .background(VgColors.Background, CircleShape)
                        .padding(3.dp)
                        .background(VgColors.SurfaceHigh, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(badge, contentDescription = null, tint = VgColors.Primary, modifier = Modifier.size(18.dp))
                }
            }
            if (listening) {
                // The 8 dp recording dot: a status colour, not the state's only signal.
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(8.dp)
                        .background(VgColors.ErrorRed, CircleShape),
                )
            }
        }
    }
}

/**
 * Follows the pointer that went [down] until it lifts, wherever it moves: sliding off the button
 * while talking must not cut the learner off.
 *
 * @return how long the pointer was held, or null when the system cancelled the gesture.
 */
private suspend fun AwaitPointerEventScope.awaitReleaseHeldMillis(down: PointerInputChange): Long? {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (!change.pressed) {
            // A synthesised cancel arrives already consumed; a real lift does not.
            if (change.isConsumed) return null
            change.consume()
            return change.uptimeMillis - down.uptimeMillis
        }
    }
}

/** 0..1 loop that drives the thinking arc and the speaking pulse. Composed only while busy. */
@Composable
private fun rememberBusyPhase(): State<Float> {
    val transition = rememberInfiniteTransition(label = "micBusy")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "micBusyPhase",
    )
}

/** Grows and brightens with the mic level. Stays inside [MicRingOverflow] at full level. */
private fun DrawScope.drawAmplitudeRing(discRadius: Float, color: Color, level: Float) {
    val strokeWidth = 2.dp.toPx() + level * 3.dp.toPx()
    val radius = discRadius + 2.dp.toPx() + level * 7.dp.toPx()
    drawCircle(
        color = color.copy(alpha = 0.22f * level),
        radius = radius,
    )
    drawCircle(
        color = color.copy(alpha = 0.45f + 0.55f * level),
        radius = radius,
        style = Stroke(width = strokeWidth),
    )
}

private fun DrawScope.drawThinkingArc(discRadius: Float, color: Color, phase: Float) {
    val radius = discRadius + 5.dp.toPx()
    val strokeWidth = 3.dp.toPx()
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2f, radius * 2f)
    drawArc(
        color = color.copy(alpha = 0.3f),
        startAngle = 0f,
        sweepAngle = 360f,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = strokeWidth),
    )
    drawArc(
        color = color,
        startAngle = phase * 360f - 90f,
        sweepAngle = 100f,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
    )
}

@Preview(
    name = "Mic: listening, loud",
    widthDp = 160,
    heightDp = 160,
    showBackground = true,
    backgroundColor = 0xFF0B1220,
)
@Composable
private fun PushToTalkMicButtonListeningPreview() {
    VaniGuruTheme {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PushToTalkMicButton(
                micState = MicState.LISTENING,
                inputLevelDb = 74f,
                stateLabel = "Sun raha hoon...",
                contentDescription = "Mic",
                onPressed = {},
                onReleased = {},
            )
        }
    }
}
