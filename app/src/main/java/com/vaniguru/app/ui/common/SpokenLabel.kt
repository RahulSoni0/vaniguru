package com.vaniguru.app.ui.common

import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * The app-wide "hear this label" gesture (docs/REVAMP_SPEC.md conventions): [label] is the
 * element's content description, a tap does [onClick], and a long-press speaks [label] through the
 * controller and does nothing else (R17).
 */
fun Modifier.spokenLabel(label: String, onSpeak: (String) -> Unit, onClick: () -> Unit): Modifier =
    this
        .semantics(mergeDescendants = true) { contentDescription = label }
        .combinedClickable(
            role = Role.Button,
            onClickLabel = label,
            onLongClick = { onSpeak(label) },
            onClick = onClick,
        )
