package com.vaniguru.app.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.ui.common.MainIcons
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.spokenLabel
import com.vaniguru.app.ui.components.PushToTalkMicButton
import com.vaniguru.app.ui.theme.VgColors

/**
 * The mic dock (docs/REVAMP_SPEC.md §4.1, §4.2): Dobara and Dheere as 56 dp tonal buttons with
 * labels beside the 96 dp mic, and the status label under it as a polite live region.
 */
@Composable
fun MicDock(
    mic: MicState,
    language: AppLanguage,
    inputLevelDb: Float,
    slowSpeech: Boolean,
    onMicPressed: () -> Unit,
    onMicReleased: () -> Unit,
    onDobara: () -> Unit,
    onDheere: () -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
    micPulseKey: Any? = null,
) {
    val label = MainCopy.micLabel(language, mic)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                DockButton(StartIcons.Replay, MainCopy.again(language), false, onSpeak, onDobara, Modifier.testTag(MainTags.DOBARA))
            }
            PushToTalkMicButton(
                micState = mic,
                inputLevelDb = inputLevelDb,
                stateLabel = label,
                contentDescription = MainCopy.mic(language),
                onPressed = onMicPressed,
                onReleased = onMicReleased,
                pulseKey = micPulseKey,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                DockButton(MainIcons.Slow, MainCopy.slow(language), slowSpeech, onSpeak, onDheere, Modifier.testTag(MainTags.DHEERE))
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = VgColors.OnBackground,
            textAlign = TextAlign.Center,
            // Two lines are always reserved, so the conversation does not jump when the label wraps.
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(MainTags.STATUS_LABEL),
        )
    }
}

@Composable
private fun DockButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onSpeak: (String) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.spokenLabel(label, onSpeak, onClick).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .background(if (selected) VgColors.Primary else VgColors.SurfaceHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) VgColors.OnPrimary else VgColors.Primary)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = VgColors.OnBackground, maxLines = 1)
    }
}

/** The amber "Shor zyada hai" pill above the dock while the room is too loud (§4.2). */
@Composable
fun NoisePill(language: AppLanguage, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(VgColors.NoiseAmberContainer, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(MainTags.NOISE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(VgColors.NoiseAmber, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(MainCopy.noisy(language), style = MaterialTheme.typography.labelMedium, color = VgColors.NoiseAmber)
    }
}


/**
 * An inline output notice above the dock (docs/REVAMP_SPEC.md §5.7): "Awaaz band hai — volume
 * badhaiye" when media volume is 0, or the one-time "no voice" notice (O-9). Long-press speaks it
 * where speech can still be heard; a polite live region lets TalkBack read it.
 */
@Composable
fun OutputNotice(text: String, tag: String, onSpeak: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .background(VgColors.NoiseAmberContainer, RoundedCornerShape(12.dp))
            .spokenLabel(text, onSpeak) {}
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MainIcons.VolumeOff, contentDescription = null, tint = VgColors.NoiseAmber, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = VgColors.NoiseAmber)
    }
}
