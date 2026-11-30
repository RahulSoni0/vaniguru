package com.vaniguru.app.ui.main

import com.vaniguru.app.domain.OrchestratorState
import com.vaniguru.app.domain.VoiceState

/**
 * The mic's look and label (docs/REVAMP_SPEC.md §4.2). Derived in the ViewModel from the
 * orchestrator state: there is no new `VoiceState`. Pure Kotlin.
 */
enum class MicState {
    /** `!ready`: outline, indeterminate ring. A tap still queues the turn. */
    WARMING,
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    /** A `stop` badge: a tap is a barge-in. */
    SPEAKING,
    /** A `help` badge: the learner's turn to answer. */
    FOLLOW_UP,
    /** Outline, `mic_off`: a tap asks for the permission again (S-10, R4). */
    DENIED,
    ;

    companion object {
        fun of(voice: OrchestratorState): MicState = when (voice.voiceState) {
            VoiceState.LISTENING -> LISTENING
            VoiceState.TRANSCRIBING -> TRANSCRIBING
            VoiceState.THINKING -> THINKING
            VoiceState.SPEAKING -> SPEAKING
            VoiceState.FOLLOW_UP -> if (voice.micPermissionDenied) DENIED else FOLLOW_UP
            VoiceState.IDLE -> when {
                voice.micPermissionDenied -> DENIED
                !voice.ready -> WARMING
                else -> IDLE
            }
        }
    }
}
