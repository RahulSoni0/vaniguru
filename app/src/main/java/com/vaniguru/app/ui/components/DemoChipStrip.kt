package com.vaniguru.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.ui.theme.VgColors

/** The four one-tap demo shortcuts (KRD §6). What each one does is decided by the ViewModel. */
enum class DemoChip(val label: String, val testTag: String) {
    OHMS_LAW("Ohm's Law", "chip_ohms_law"),
    PHOTOSYNTHESIS_TEACHER("Photosynthesis (Teacher)", "chip_photosynthesis_teacher"),
    VIVA("Viva Quiz", "chip_viva"),
    NOISE("Simulate Noise Error", "chip_noise"),
}

const val DEMO_STRIP_TOGGLE_TEST_TAG = "toggle_demo_strip"

private val ChipShape = RoundedCornerShape(14.dp)
private val ChipPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
private val ChipRows: List<List<DemoChip>> = DemoChip.entries.chunked(2)

/**
 * A 2×2 grid of demo chips that collapses to zero height. The bottom gap is part of the strip so
 * that it disappears together with the chips.
 */
@Composable
fun DemoChipStrip(
    expanded: Boolean,
    onChip: (DemoChip) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = expanded,
        modifier = modifier,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ChipRows.forEach { rowChips ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowChips.forEach { chip ->
                        DemoChipButton(
                            chip = chip,
                            onClick = { onChip(chip) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DemoChipButton(
    chip: DemoChip,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(chip.testTag),
        shape = ChipShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = VgColors.SurfaceHigh,
            contentColor = VgColors.OnBackground,
        ),
        border = BorderStroke(1.dp, VgColors.Outline),
        contentPadding = ChipPadding,
    ) {
        Text(
            text = chip.label,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Shows or hides [DemoChipStrip]. Disabled while the strip is forced open (mic permission denied),
 * because the chips are then the only way to use the app.
 */
@Composable
fun DemoStripToggle(
    expanded: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stateText = if (expanded) "Demo chips khule hain" else "Demo chips band hain"
    TextButton(
        onClick = onToggle,
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(DEMO_STRIP_TOGGLE_TEST_TAG)
            .semantics { stateDescription = stateText },
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = VgColors.Primary,
            disabledContentColor = VgColors.OnSurfaceMuted,
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = "Demo",
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
        Spacer(Modifier.width(6.dp))
        Caret(pointsUp = expanded, color = LocalContentColor.current)
    }
}

/** Small triangle drawn by hand: material-icons-extended is not on the classpath. */
@Composable
private fun Caret(
    pointsUp: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(width = 10.dp, height = 6.dp)) {
        val base = if (pointsUp) size.height else 0f
        val tip = if (pointsUp) 0f else size.height
        val triangle = Path().apply {
            moveTo(0f, base)
            lineTo(size.width, base)
            lineTo(size.width / 2f, tip)
            close()
        }
        drawPath(triangle, color)
    }
}
