package com.vaniguru.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpDetectionTest {
    @Test fun pronounsPointBack() {
        listOf("Aur iski unit kya hai?", "Iska formula batao", "uske baare mein aur batao", "What is its unit?",
            "Why does this happen?", "इसका सूत्र क्या है?").forEach { assertTrue(it, IntentRouter.isFollowUp(it)) }
    }

    @Test fun connectiveOpeners() {
        listOf("Aur example do", "And the formula?", "Phir kya hota hai?").forEach { assertTrue(it, IntentRouter.isFollowUp(it)) }
    }

    @Test fun freshQuestionsAreNot() {
        listOf("Bharat ki rajdhani kya hai?", "Barah guna barah kitna hota hai?", "Class 9 Science, sound kaise travel karta hai?",
            "Newton ka teesra niyam kya hai?", "Aur", "").forEach { assertFalse(it, IntentRouter.isFollowUp(it)) }
    }
}
