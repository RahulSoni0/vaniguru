package com.vaniguru.app.domain

/**
 * CONTRACT FILE — owned by the foundation. Do not change.
 *
 * IDLE → LISTENING → TRANSCRIBING → THINKING → SPEAKING → FOLLOW_UP
 *
 * FOLLOW_UP means VaniGuru has asked a question (Socratic check-in or a viva question) and is
 * waiting for the learner's spoken answer. It behaves like IDLE for the mic button, but the next
 * transcript is evaluated as an answer instead of being routed as a fresh doubt.
 */
enum class VoiceState {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    FOLLOW_UP,
}
