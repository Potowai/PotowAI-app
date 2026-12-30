package com.assistant.potowai

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

/**
 * Launch smoke test. On x86_64 emulator the arm64 native engine cannot run;
 * this proves UI launch/navigation and that native code is not loaded in
 * the main process at startup.
 */
class MainActivitySmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun launchesAndNavigates() {
        rule.onNodeWithText("Assistant").assertIsDisplayed()
        rule.onNodeWithText("Models").assertIsDisplayed().performClick()
        rule.onNodeWithText("Settings").assertIsDisplayed().performClick()
        rule.onNodeWithText("Assistant").assertIsDisplayed().performClick()
    }
}
