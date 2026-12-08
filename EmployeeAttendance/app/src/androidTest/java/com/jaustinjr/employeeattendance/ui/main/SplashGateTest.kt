package com.jaustinjr.employeeattendance.ui.main

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Modeled on [StartupGateTest] and [OnboardingGateTest]: the app must never be **composed** behind
 * the splash, or the location ViewModels and the permission prompt would start under it. These
 * count compositions rather than asserting on visibility.
 */
@RunWith(AndroidJUnit4::class)
class SplashGateTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun appIsNotComposedWhileTheSplashIsShown() {
        val compositions = AtomicInteger(0)

        compose.setContent {
            SplashGate(showSplash = true, splash = { Text("splash") }) {
                compositions.incrementAndGet()
                Text("app")
            }
        }

        compose.onNodeWithText("splash").assertIsDisplayed()
        assertEquals("app was composed behind the splash", 0, compositions.get())
    }

    @Test
    fun showSplashFalseRendersTheAppWithoutTheSplash() {
        compose.setContent {
            SplashGate(showSplash = false, splash = { Text("splash") }) { Text("app") }
        }

        compose.onNodeWithText("app").assertIsDisplayed()
        compose.onNodeWithText("splash").assertDoesNotExist()
    }

    @Test
    fun finishingTheSplashHandsOffToTheAppComposedOnce() {
        val compositions = AtomicInteger(0)
        var showSplash by mutableStateOf(true)

        compose.setContent {
            SplashGate(showSplash = showSplash, splash = { Text("splash") }) {
                compositions.incrementAndGet()
                Text("app")
            }
        }
        compose.waitForIdle()

        showSplash = false
        compose.waitForIdle()

        compose.onNodeWithText("app").assertIsDisplayed()
        compose.onNodeWithText("splash").assertDoesNotExist()
        assertEquals("app composed more than once by the hand-off", 1, compositions.get())
    }
}
