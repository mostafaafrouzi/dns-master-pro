package com.afrouzi.dnsmaster

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.afrouzi.dnsmaster.store.StoreFeatures
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp")
class MainAppShellTest {

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Before
    fun waitForStart() = rule.waitForIdle()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun backReturnsToThePreviousScreenBeforeLeaving() {
        rule.onNodeWithText("Servers").performClick()
        rule.onNodeWithContentDescription("Add Custom DNS").performClick()
        rule.onNodeWithContentDescription("Add Custom DNS").assertDoesNotExist()
        back()
        rule.onNodeWithContentDescription("Add Custom DNS").assertExists()
        back()
        rule.onNodeWithText("Quick Switch").assertExists()
        back()
        assertTrue(rule.activity.isFinishing)
    }

    @Test
    fun settingsMatchTheStore() {
        rule.onNodeWithText("Settings").performClick()
        val doh = rule.onNodeWithText("DNS over HTTPS (DoH)")
        if (StoreFeatures.DOH) doh.assertExists() else doh.assertDoesNotExist()
        val expected = when (BuildConfig.FLAVOR) {
            "standard" -> setOf("Other apps on CafeBazaar", "Other apps on Myket", "GitHub Profile")
            "myket" -> setOf("Other apps on Myket")
            else -> setOf("Other apps on CafeBazaar")
        }
        for (link in listOf("Other apps on CafeBazaar", "Other apps on Myket", "GitHub Profile")) {
            if (link in expected) rule.onNodeWithText(link).assertExists()
            else rule.onNodeWithText(link).assertDoesNotExist()
        }
    }

    @Test
    fun serviceTestIsShown() {
        rule.onNode(hasText("Speed Test") and isSelectable()).performClick()
        rule.onNodeWithText("Which DNS opens this service?").assertExists()
        rule.onNodeWithText("Docker").performScrollTo().performClick()
        rule.onNodeWithText("Test Docker").assertExists()
        rule.onNodeWithText("Choose a game").performScrollTo().assertIsEnabled()
    }
}
