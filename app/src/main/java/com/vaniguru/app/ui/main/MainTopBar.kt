package com.vaniguru.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.theme.VgColors

object MainTags {
    const val TOP_BAR = "main_top_bar"
    const val TITLE = "main_title"
    const val NEW_SESSION = "new_session"
    const val BACK_HINT = "main_back_hint"
    const val STATUS_DOT = "main_status_dot"
    const val SETTINGS = "main_settings"
    const val CONVERSATION = "main_conversation"
    const val STARTER = "main_starter"
    const val GREETING = "main_greeting"
    const val NEW_ANSWER = "main_new_answer"
    const val NOISE = "main_noise"
    const val VOLUME_ZERO = "main_volume_zero"
    const val NO_VOICE = "main_no_voice"
    const val STATUS_LABEL = "state_label"
    const val DOBARA = "btn_dobara_bolo"
    const val DHEERE = "btn_dheere_bolo"
    const val INTAKE = "viva_intake"
    const val INTAKE_CANCEL = "viva_intake_cancel"
    fun intakeOption(id: String) = "viva_opt_$id"
}

/**
 * The 56 dp top bar (docs/REVAMP_SPEC.md §0.7): role and language as one text button
 * ("Student · Hinglish", opens Settings), the 10 dp status dot (green ready, amber degraded),
 * "New session" (disabled until the session has an answer) and the Settings gear. No picture, no
 * name, no class.
 */
@Composable
fun MainTopBar(
    role: AppMode,
    language: AppLanguage,
    fullyReady: Boolean,
    newSessionEnabled: Boolean,
    onTitle: () -> Unit,
    onStatus: () -> Unit,
    onNewSession: () -> Unit,
    onSettings: () -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = MainCopy.roleAndLanguage(language, role)
    Row(
        modifier.fillMaxWidth().height(56.dp).testTag(MainTags.TOP_BAR),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(48.dp)
                .spokenLabel(title, onSpeak, onTitle)
                .testTag(MainTags.TITLE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val status = if (fullyReady) MainCopy.statusReady(language) else MainCopy.statusBasic(language)
        Box(
            Modifier.size(48.dp).spokenLabel(status, onSpeak, onStatus).testTag(MainTags.STATUS_DOT),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(10.dp).background(if (fullyReady) VgColors.OfflineGreen else VgColors.NoiseAmber, CircleShape))
        }
        val newSession = MainCopy.newSession(language)
        // Still spoken on long-press while disabled; a tap does nothing until there is an answer.
        Box(
            Modifier
                .size(48.dp)
                .spokenLabel(newSession, onSpeak) { if (newSessionEnabled) onNewSession() }
                .alpha(if (newSessionEnabled) 1f else 0.4f)
                .testTag(MainTags.NEW_SESSION),
            contentAlignment = Alignment.Center,
        ) {
            Icon(MainIcons.AddComment, contentDescription = null, tint = VgColors.OnBackground)
        }
        val settings = MainCopy.settings(language)
        Box(
            Modifier.size(48.dp).spokenLabel(settings, onSpeak, onSettings).testTag(MainTags.SETTINGS),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Settings, contentDescription = null, tint = VgColors.OnBackground)
        }
    }
}
