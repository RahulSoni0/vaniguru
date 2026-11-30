package com.vaniguru.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.ui.theme.VgColors

object TopStatusBarTags {
    const val OFFLINE_PILL = "pill_offline"
    const val NOISE_PILL = "pill_noise"

    /** The secondary pill shown while the NCERT content pack is usable (KRD §10.5). */
    const val NCERT_PILL = "pill_ncert"

    const val TOGGLE_STUDENT = "toggle_student"
    const val TOGGLE_TEACHER = "toggle_teacher"
    const val LANGUAGE_CHIP = "chip_language"

    /** Tag of one entry in the language menu, e.g. `lang_TAMIL`. */
    fun languageOption(language: AppLanguage): String = "lang_${language.name}"
}

const val NOISE_PILL_LABEL = "Shor zyada hai"

/** Classes 6 to 12, written with an en dash as in KRD §10.5. */
const val NCERT_PILL_LABEL = "NCERT 6–12"

/** What TalkBack says for [NCERT_PILL_LABEL], which it would otherwise read as "six twelve". */
private const val NCERT_PILL_DESCRIPTION = "NCERT kaksha 6 se 12 ki kitaabein offline taiyaar hain"

private val PillSpacing = 8.dp
private val PillLineSpacing = 4.dp
private val PillLineMinHeight = 28.dp
private val PillShape = RoundedCornerShape(50)
private val ToggleShape = RoundedCornerShape(14.dp)
private val ToggleThumbShape = RoundedCornerShape(11.dp)

/**
 * Row 1: the offline pill, the secondary NCERT pill while [knowledgeReady] and, while
 * [noiseWarning], the amber noise pill.
 * Row 2: the Student / Teacher toggle and the language chip with its menu.
 *
 * On a 360 dp screen row 1 is 328 dp wide. The offline and NCERT pills share it comfortably
 * (roughly 265 dp); with the noise pill as well the three need roughly 390 dp, so the noise pill
 * drops to a second line for as long as the warning lasts. Nothing is clipped and the pills that
 * are always there do not move.
 *
 * Stateless: the menu's open state is hoisted through [languageMenuExpanded].
 */
@Composable
fun TopStatusBar(
    offlineLabel: String,
    noiseWarning: Boolean,
    knowledgeReady: Boolean,
    mode: AppMode,
    language: AppLanguage,
    languageMenuExpanded: Boolean,
    onModeSelected: (AppMode) -> Unit,
    onLanguageMenuExpandedChange: (Boolean) -> Unit,
    onLanguageSelected: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PillFlow(modifier = Modifier.fillMaxWidth()) {
            StatusPill(
                label = offlineLabel,
                contentColor = VgColors.OfflineGreen,
                containerColor = VgColors.OfflineGreenContainer,
                modifier = Modifier.testTag(TopStatusBarTags.OFFLINE_PILL),
            )
            if (knowledgeReady) {
                StatusPill(
                    label = NCERT_PILL_LABEL,
                    contentColor = VgColors.OnSurfaceMuted,
                    containerColor = VgColors.Surface,
                    modifier = Modifier.testTag(TopStatusBarTags.NCERT_PILL),
                    borderColor = VgColors.Outline,
                    showDot = false,
                    description = NCERT_PILL_DESCRIPTION,
                )
            }
            if (noiseWarning) {
                StatusPill(
                    label = NOISE_PILL_LABEL,
                    contentColor = VgColors.NoiseAmber,
                    containerColor = VgColors.NoiseAmberContainer,
                    modifier = Modifier.testTag(TopStatusBarTags.NOISE_PILL),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeToggle(
                mode = mode,
                onModeSelected = onModeSelected,
                modifier = Modifier.weight(1f),
            )
            LanguageChip(
                language = language,
                menuExpanded = languageMenuExpanded,
                onMenuExpandedChange = onLanguageMenuExpandedChange,
                onLanguageSelected = onLanguageSelected,
            )
        }
    }
}

/**
 * Lays the status pills out left to right and starts a new line when the next pill does not fit,
 * so a narrow screen or a large font wraps the row instead of clipping it. A pill wider than the
 * whole row is held to the row's width and ellipsises its own label.
 *
 * Each line is at least [PillLineMinHeight] tall, the height row 1 has always had, with its pills
 * centred vertically; a single line therefore measures exactly as it did before pills could wrap.
 */
@Composable
private fun PillFlow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = PillSpacing.roundToPx()
        val lineGap = PillLineSpacing.roundToPx()
        val minLineHeight = PillLineMinHeight.roundToPx()
        val maxWidth = constraints.maxWidth
        val pillConstraints = Constraints(maxWidth = maxWidth)

        val lines = mutableListOf<MutableList<Placeable>>()
        var lineWidth = 0
        var widestLine = 0
        measurables.forEach { measurable ->
            val pill = measurable.measure(pillConstraints)
            val line = lines.lastOrNull()
            // Compared as Long: maxWidth is Int.MAX_VALUE when the width is unbounded.
            if (line != null && lineWidth.toLong() + gap + pill.width <= maxWidth) {
                line.add(pill)
                lineWidth += gap + pill.width
            } else {
                lines.add(mutableListOf(pill))
                lineWidth = pill.width
            }
            widestLine = maxOf(widestLine, lineWidth)
        }

        val lineHeights = lines.map { line -> maxOf(minLineHeight, line.maxOf { it.height }) }
        val contentHeight = if (lines.isEmpty()) {
            minLineHeight
        } else {
            lineHeights.sum() + lineGap * (lines.size - 1)
        }

        layout(
            width = constraints.constrainWidth(widestLine),
            height = constraints.constrainHeight(contentHeight),
        ) {
            var y = 0
            lines.forEachIndexed { index, line ->
                val lineHeight = lineHeights[index]
                var x = 0
                line.forEach { pill ->
                    pill.placeRelative(x, y + (lineHeight - pill.height) / 2)
                    x += pill.width + gap
                }
                y += lineHeight + lineGap
            }
        }
    }
}

/**
 * A non-interactive status pill: a label, by default behind a coloured dot, read as one node by
 * TalkBack.
 *
 * The secondary style (NCERT) drops the dot, takes a quiet [borderColor] and tighter side padding,
 * which saves 18 dp of width, but keeps the same height so pills on one line align.
 *
 * @param description spoken instead of [label] when the label alone would be read badly.
 */
@Composable
private fun StatusPill(
    label: String,
    contentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
    borderColor: Color = contentColor,
    showDot: Boolean = true,
    description: String? = null,
) {
    Row(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                if (description != null) contentDescription = description
            }
            .background(containerColor, PillShape)
            .border(1.dp, borderColor, PillShape)
            .padding(horizontal = if (showDot) 10.dp else 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(contentColor, CircleShape),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Two-segment Student / Teacher selector built on foundation `selectable` (stable API). */
@Composable
private fun ModeToggle(
    mode: AppMode,
    onModeSelected: (AppMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(ToggleShape)
            .background(VgColors.Surface)
            .border(1.dp, VgColors.Outline, ToggleShape)
            .selectableGroup(),
    ) {
        ModeSegment(
            label = "Student",
            selected = mode == AppMode.STUDENT,
            onClick = { onModeSelected(AppMode.STUDENT) },
            modifier = Modifier
                .weight(1f)
                .testTag(TopStatusBarTags.TOGGLE_STUDENT),
        )
        ModeSegment(
            label = "Teacher",
            selected = mode == AppMode.TEACHER,
            onClick = { onModeSelected(AppMode.TEACHER) },
            modifier = Modifier
                .weight(1f)
                .testTag(TopStatusBarTags.TOGGLE_TEACHER),
        )
    }
}

@Composable
private fun ModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp)
            .background(
                color = if (selected) VgColors.Primary else Color.Transparent,
                shape = ToggleThumbShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) VgColors.OnPrimary else VgColors.OnBackground,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Shows the active language; tapping opens a menu with Hinglish, Hindi, Tamil and English. */
@Composable
private fun LanguageChip(
    language: AppLanguage,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onLanguageSelected: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = com.vaniguru.app.ui.main.MainCopy.languageStatus(language)
    Box(modifier = modifier) {
        Button(
            onClick = { onMenuExpandedChange(true) },
            modifier = Modifier
                .height(48.dp)
                .testTag(TopStatusBarTags.LANGUAGE_CHIP)
                .semantics { contentDescription = description },
            shape = ToggleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = VgColors.SurfaceHigh,
                contentColor = VgColors.OnBackground,
            ),
            border = BorderStroke(1.dp, VgColors.Outline),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Text(
                text = language.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            MenuCaret(color = VgColors.OnSurfaceMuted)
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { onMenuExpandedChange(false) },
            containerColor = VgColors.SurfaceHigh,
        ) {
            AppLanguage.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.label,
                            color = if (option == language) VgColors.Primary else VgColors.OnBackground,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (option == language) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        onMenuExpandedChange(false)
                        onLanguageSelected(option)
                    },
                    modifier = Modifier.testTag(TopStatusBarTags.languageOption(option)),
                )
            }
        }
    }
}

@Composable
private fun MenuCaret(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(width = 10.dp, height = 6.dp)) {
        val triangle = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width / 2f, size.height)
            close()
        }
        drawPath(triangle, color)
    }
}
