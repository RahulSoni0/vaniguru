package com.vaniguru.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.domain.AppMode
import com.vaniguru.app.domain.Languages
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.components.DemoChip
import com.vaniguru.app.ui.components.DemoChipStrip
import com.vaniguru.app.ui.main.MainCopy
import com.vaniguru.app.ui.onboarding.StartCopy
import com.vaniguru.app.ui.theme.VgColors

object SettingsTags {
    const val SHEET = "settings_sheet"
    const val NEW_SESSION = "settings_new_session"
    const val STATUS = "settings_status"
    const val DEMO = "settings_demo"
    const val OUTPUT_VOICE = "settings_output_voice"
    const val OUTPUT_TEXT = "settings_output_text"
    const val NO_VOICE = "settings_no_voice"
    const val INSTALL_VOICE = "settings_install_voice"
    fun language(l: AppLanguage) = "settings_lang_${l.name}"
}

/** What the sheet shows: the session's choices and the status row (docs/REVAMP_SPEC.md §0.7). */
data class SettingsState(
    val language: AppLanguage,
    val role: AppMode,
    val slowSpeech: Boolean,
    /** Answers come as text only right now (chosen, or no voice for the language, §5.7). */
    val textOnly: Boolean = false,
    /** The phone has no TTS voice for the language, so text-only is forced (O-9). */
    val noVoice: Boolean = false,
    val aiReady: Boolean,
    val packReady: Boolean,
    val speechModelReady: Boolean,
    val demoAvailable: Boolean,
    val version: String,
    /** "Naya session" is enabled once the session has an answer (§0.7). */
    val newSessionEnabled: Boolean = true,
    /** The languages this build offers, in the §00.6.1 order. */
    val languages: List<AppLanguage> = Languages.ORDER,
    /** Languages with no installed offline voice on this phone (§00.6.2). */
    val voiceless: Set<AppLanguage> = emptySet(),
) {
    val statusLine: String
        get() = listOf(
            if (aiReady) MainCopy.aiReady(language) else MainCopy.aiMissing(language),
            if (packReady) MainCopy.packReady(language) else MainCopy.packMissing(language),
            if (speechModelReady) MainCopy.sttReady(language) else MainCopy.sttMissing(language),
        ).joinToString(" · ")
}

class SettingsActions(
    val onLanguage: (AppLanguage) -> Unit = {},
    val onRole: (AppMode) -> Unit = {},
    val onSlowSpeech: (Boolean) -> Unit = {},
    /** True for "Sirf Text". */
    val onOutputMode: (Boolean) -> Unit = {},
    /** "Naya session": the same as the top-bar button. */
    val onNewSession: () -> Unit = {},
    /** "Install voice": the system TTS install screen; the app itself never touches the network. */
    val onInstallVoice: () -> Unit = {},
    val onDemoChip: (DemoChip) -> Unit = {},
    val onSpeak: (String) -> Unit = {},
    val onDismiss: () -> Unit = {},
)


/**
 * The Settings sheet (docs/REVAMP_SPEC.md §0.7, §4.3, §00.5, §00.6): plain headers, the role as a
 * two-segment control, every offered language with its voice status and "Install voice".
 * Grids, not one-line rows (R6). Every change
 * applies at once to the controller and lives for the session only; nothing is written. There is
 * no Save button. The Demo section exists only on debug builds and emulators (§4.1).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(state: SettingsState, actions: SettingsActions) {
    ModalBottomSheet(
        onDismissRequest = actions.onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = VgColors.Surface,
    ) {
        SettingsContent(state, actions)
    }
}

/** The sheet's body, separate so it can be previewed and tested without a sheet. */
@Composable
fun SettingsContent(state: SettingsState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val l = state.language
    var demoOpen by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(SettingsTags.SHEET),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(MainCopy.settings(l), style = MaterialTheme.typography.headlineSmall, color = VgColors.OnBackground, modifier = Modifier.weight(1f))
                Box(Modifier.size(48.dp).spokenLabel(MainCopy.close(l), actions.onSpeak, actions.onDismiss), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = VgColors.OnBackground)
                }
            }
        }
        // The role is a two-segment control with no header (§00.5): "Student | Teacher".
        item {
            Grid(listOf(listOf(AppMode.STUDENT, AppMode.TEACHER))) { role ->
                Choice(
                    label = if (role == AppMode.TEACHER) MainCopy.teacherShort(l) else MainCopy.studentShort(l),
                    selected = role == state.role,
                    onSpeak = actions.onSpeak,
                    tag = "settings_role_${role.name}",
                ) { actions.onRole(role) }
            }
        }
        item { Header(MainCopy.languageHeader(l)) }
        item {
            // A scrolling 2-column list of every offered language (§00.8 F9), each in its own
            // script, with the same "No voice yet" badge as the Language step.
            Grid(state.languages.chunked(2)) { language ->
                Choice(
                    label = StartCopy.languageName(language),
                    sub = if (language in state.voiceless) StartCopy.noVoice(language) else null,
                    selected = language == state.language,
                    onSpeak = actions.onSpeak,
                    tag = SettingsTags.language(language),
                ) { actions.onLanguage(language) }
            }
        }
        item {
            // §00.6.2: whether this language has an installed offline voice, and how to get one.
            val installed = l !in state.voiceless
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (installed) MainIcons.GraphicEq else MainIcons.VolumeOff,
                    contentDescription = null,
                    tint = VgColors.OnSurfaceMuted,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    if (installed) MainCopy.voiceInstalled(l) else MainCopy.voiceNeedsInstall(l),
                    style = MaterialTheme.typography.labelMedium,
                    color = VgColors.OnSurfaceMuted,
                    modifier = Modifier.weight(1f),
                )
                if (!installed) {
                    val label = MainCopy.installVoice(l)
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .border(BorderStroke(1.dp, VgColors.Primary), RoundedCornerShape(12.dp))
                            .spokenLabel(label, actions.onSpeak, actions.onInstallVoice)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag(SettingsTags.INSTALL_VOICE),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.titleSmall, color = VgColors.Primary)
                    }
                }
            }
        }
        item { Header(MainCopy.answersHeader(l)) }
        item {
            Grid(listOf(listOf(false, true))) { text ->
                Choice(
                    label = if (text) MainCopy.textOnly(l) else MainCopy.voiceAndText(l),
                    selected = text == state.textOnly,
                    onSpeak = actions.onSpeak,
                    tag = if (text) SettingsTags.OUTPUT_TEXT else SettingsTags.OUTPUT_VOICE,
                ) { actions.onOutputMode(text) }
            }
        }
        if (state.noVoice) {
            item {
                Row(Modifier.fillMaxWidth().testTag(SettingsTags.NO_VOICE), verticalAlignment = Alignment.CenterVertically) {
                    Icon(MainIcons.VolumeOff, contentDescription = null, tint = VgColors.OnSurfaceMuted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(MainCopy.noVoice(l, l), style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted)
                }
            }
        }
        item {
            val label = MainCopy.slowSpeech(l)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .spokenLabel(label, actions.onSpeak) { actions.onSlowSpeech(!state.slowSpeech) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MainIcons.Slow, contentDescription = null, tint = VgColors.Primary)
                Spacer(Modifier.width(12.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, modifier = Modifier.weight(1f))
                Switch(
                    checked = state.slowSpeech,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = VgColors.Primary, checkedThumbColor = VgColors.OnPrimary),
                )
            }
        }
        item {
            val label = MainCopy.newSession(l)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .spokenLabel(label, actions.onSpeak) { if (state.newSessionEnabled) actions.onNewSession() }
                    .alpha(if (state.newSessionEnabled) 1f else 0.4f)
                    .testTag(SettingsTags.NEW_SESSION),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MainIcons.AddComment, contentDescription = null, tint = VgColors.Primary)
                Spacer(Modifier.width(12.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, modifier = Modifier.weight(1f))
            }
        }
        item {
            Row(Modifier.fillMaxWidth().testTag(SettingsTags.STATUS), verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = VgColors.OnSurfaceMuted, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(state.statusLine, style = MaterialTheme.typography.labelMedium, color = VgColors.OnSurfaceMuted)
            }
        }
        if (state.demoAvailable) {
            item {
                Column(Modifier.testTag(SettingsTags.DEMO)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .spokenLabel(MainCopy.demo(l), actions.onSpeak) { demoOpen = !demoOpen },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(MainCopy.demo(l), style = MaterialTheme.typography.titleMedium, color = VgColors.OnBackground, modifier = Modifier.weight(1f))
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = VgColors.OnSurfaceMuted,
                            modifier = Modifier.rotate(if (demoOpen) 180f else 0f),
                        )
                    }
                    DemoChipStrip(expanded = demoOpen, onChip = {
                        actions.onDismiss()
                        actions.onDemoChip(it)
                    })
                }
            }
        }
        item {
            Text(
                "v${state.version}",
                style = MaterialTheme.typography.labelMedium,
                color = VgColors.OnSurfaceMuted,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = VgColors.OnSurfaceMuted)
}

@Composable
private fun <T> Grid(rows: List<List<T>>, cell: @Composable (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { item -> Box(Modifier.weight(1f)) { cell(item) } }
            }
        }
    }
}

/** A 48 dp selectable chip; long-press speaks [spoken] (by default the label). */
@Composable
private fun Choice(
    label: String,
    selected: Boolean,
    onSpeak: (String) -> Unit,
    tag: String,
    spoken: String = label,
    sub: String? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(if (selected) VgColors.Primary else Color.Transparent, RoundedCornerShape(12.dp))
            .border(BorderStroke(1.dp, if (selected) VgColors.Primary else VgColors.Outline), RoundedCornerShape(12.dp))
            .spokenLabel(spoken, onSpeak, onClick)
            .semantics { role = Role.RadioButton; this.selected = selected }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) VgColors.OnPrimary else VgColors.OnBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) VgColors.OnPrimary else VgColors.NoiseAmber,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}
