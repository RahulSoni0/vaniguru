package com.vaniguru.app.ui.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.ui.common.StartType
import com.vaniguru.app.ui.theme.VgColors

/**
 * R. Role (step 2, docs/REVAMP_SPEC.md §0.3, §00.5): two large tiles, "Student" and "Teacher"
 * (स्टूडेंट / टीचर in Hindi), no Hindi role words and no gloss. A tap selects
 * and advances at once; with the mic already allowed, a spoken keyword works too. No skip.
 */
@Composable
internal fun ColumnScope.RoleStep(state: OnboardingUiState, viewModel: OnboardingViewModel) {
    val l = state.labelLanguage
    // Plain labels, no gloss line (docs/REVAMP_SPEC.md §00.5).
    StepTitle(StartCopy.roleTitle(l), StartCopy.roleTitle(l))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RoleTile(
            glyph = "🧒",
            label = StartCopy.student(l),
            gloss = null,
            selected = state.role == AppMode.STUDENT,
            tag = "onb_role_student",
            onClick = { viewModel.onRoleTapped(AppMode.STUDENT) },
            onLongClick = { viewModel.onSpeakLabel(StartCopy.student(l)) },
        )
        RoleTile(
            glyph = "🧑‍🏫",
            label = StartCopy.teacher(l),
            gloss = null,
            selected = state.role == AppMode.TEACHER,
            tag = "onb_role_teacher",
            onClick = { viewModel.onRoleTapped(AppMode.TEACHER) },
            onLongClick = { viewModel.onSpeakLabel(StartCopy.teacher(l)) },
        )
    }
    VoiceRow(state, viewModel)
}

@Composable
private fun RoleTile(
    glyph: String,
    label: String,
    gloss: String?,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) VgColors.SurfaceHigh else VgColors.Surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) VgColors.Primary else VgColors.Outline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 132.dp)
            .testTag(tag)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(glyph, fontSize = 40.sp, lineHeight = 48.sp)
            Text(label, style = StartType.headline, color = VgColors.OnBackground)
            if (gloss != null) Text(gloss, style = StartType.body, color = VgColors.OnSurfaceMuted)
        }
    }
}
