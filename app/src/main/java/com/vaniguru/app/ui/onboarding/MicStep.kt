package com.vaniguru.app.ui.onboarding

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.vaniguru.app.domain.AppLanguage
import com.vaniguru.app.ui.common.StartIcons
import com.vaniguru.app.ui.common.StartType
import com.vaniguru.app.ui.common.canAskForMic
import com.vaniguru.app.ui.common.findActivity
import com.vaniguru.app.ui.common.hasMicPermission
import com.vaniguru.app.ui.common.openAppSettings
import com.vaniguru.app.ui.theme.VgColors

/**
 * P. Mic explanation (step 3, only when the mic is not granted, docs/REVAMP_SPEC.md §3.2): why VaniGuru listens, that the voice
 * never leaves the phone, then the system dialog, launched only from "Mic chalu karein" (S-9).
 * "Abhi nahi" is the skip (R6: no second skip control).
 */
@Composable
internal fun ColumnScope.MicStep(state: OnboardingUiState, viewModel: OnboardingViewModel, onAsked: () -> Unit = {}) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permanently = !granted && activity?.canAskForMic(askedBefore = true) == false
        viewModel.onMicResult(granted, permanently)
    }
    // A grant made in system Settings is picked up on return (R4).
    LifecycleResumeEffect(Unit) {
        if (context.hasMicPermission()) viewModel.onMicResult(granted = true, permanentlyDenied = false)
        onPauseOrDispose { }
    }
    MicExplainer(
        language = state.labelLanguage,
        denied = state.micDenied,
        permanentlyDenied = state.micPermanentlyDenied,
        onAllow = {
            viewModel.onMicAllowTapped()
            if (state.micPermanentlyDenied) {
                context.openAppSettings()
            } else {
                onAsked()
                launcher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onNotNow = viewModel::onMicNotNow,
    )
}

/**
 * The body of P, shared with the Main screen's "mic is off" sheet: before asking it explains; after
 * a denial it reassures ("Koi baat nahi…") and offers [Phir se try karein] [Aage badhein]; when the
 * dialog can no longer appear its main button opens Settings instead.
 */
@Composable
fun MicExplainer(
    language: AppLanguage,
    denied: Boolean,
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
) {
    val l = language
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier.size(96.dp).background(VgColors.SurfaceHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(StartIcons.Mic, contentDescription = null, tint = VgColors.Primary, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(16.dp))
        AnimatedContent(targetState = denied, label = "mic-body") { isDenied ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (!isDenied) {
                    Centered(StartCopy.micTitle(l), StartType.headline, VgColors.OnBackground)
                    if (l != AppLanguage.ENGLISH) Centered(StartCopy.MIC_GLOSS, StartType.body, VgColors.OnSurfaceMuted)
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = VgColors.OfflineGreen, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(StartCopy.micPrivacy(l), style = StartType.body, color = VgColors.OnBackground)
                            if (l != AppLanguage.ENGLISH) Text(StartCopy.MIC_PRIVACY_GLOSS, style = StartType.label, color = VgColors.OnSurfaceMuted)
                        }
                    }
                } else {
                    Centered(StartCopy.micDeniedBody(l), StartType.headline, VgColors.OnBackground)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onAllow,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = VgColors.Primary, contentColor = VgColors.OnPrimary),
        ) {
            val label = when {
                permanentlyDenied -> StartCopy.micSettings(l)
                denied -> StartCopy.micRetry(l)
                else -> StartCopy.micAllow(l)
            }
            Text(label, style = StartType.title)
        }
        TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (denied) StartCopy.next(l) else StartCopy.micNotNow(l), style = StartType.title, color = VgColors.OnSurfaceMuted)
        }
    }
}
