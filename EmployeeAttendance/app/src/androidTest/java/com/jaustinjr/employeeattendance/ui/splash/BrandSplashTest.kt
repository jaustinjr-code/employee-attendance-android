package com.jaustinjr.employeeattendance.ui.splash

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jaustinjr.employeeattendance.R
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hand-off contract of [BrandSplash]: it plays only once the system splash is gone (`begin`),
 * and calls `onFinished` only after the animation has played **and** startup is
 * `ready`. The clock is driven by hand so these assert on ordering, not on wall-clock sleeps.
 */
@RunWith(AndroidJUnit4::class)
class BrandSplashTest {

    @get:Rule
    val compose = createComposeRule()

    private val animationMillis = (SplashTiming.WORDMARK_MILLIS + SplashTiming.HOLD_MILLIS).toLong()

    @Test
    fun doesNotFinishWhileTheSystemSplashIsStillShowing() {
        val finished = AtomicInteger(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            BrandSplash(begin = false, ready = true, onFinished = { finished.incrementAndGet() })
        }

        compose.mainClock.advanceTimeBy(animationMillis * 4)

        assertEquals("finished before begin", 0, finished.get())
    }

    @Test
    fun startsOnceTheSystemSplashIsRemovedAfterFirstComposition() {
        // The production order: MainActivity's `systemSplashGone` is false at first composition and
        // flips later, so `begin` must be observed live, not read once.
        val finished = AtomicInteger(0)
        var begin by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            BrandSplash(begin = begin, ready = true, onFinished = { finished.incrementAndGet() })
        }

        compose.mainClock.advanceTimeBy(animationMillis * 4)
        assertEquals("finished before the system splash was removed", 0, finished.get())

        begin = true
        compose.mainClock.advanceTimeBy(animationMillis + 100)
        compose.waitForIdle()
        assertEquals(1, finished.get())
    }

    @Test
    fun doesNotFinishUntilStartupIsReady() {
        val finished = AtomicInteger(0)
        var ready by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            BrandSplash(begin = true, ready = ready, onFinished = { finished.incrementAndGet() })
        }

        compose.mainClock.advanceTimeBy(animationMillis * 4)
        assertEquals("finished before startup was ready", 0, finished.get())

        ready = true
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        assertEquals(1, finished.get())
    }

    @Test
    fun finishesOnceAfterTheAnimationWhenBeginAndReadyAreBothTrue() {
        val finished = AtomicInteger(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            BrandSplash(begin = true, ready = true, onFinished = { finished.incrementAndGet() })
        }

        compose.mainClock.advanceTimeBy(animationMillis / 2)
        assertEquals("finished mid-animation", 0, finished.get())

        compose.mainClock.advanceTimeBy(animationMillis * 2)
        assertEquals("onFinished must be called exactly once", 1, finished.get())
    }

    @Test
    fun isOneNodeAnnouncedAsTheAppNameAndDoesNotExposeTheWordmark() {
        compose.setContent {
            BrandSplash(begin = false, ready = false, onFinished = {})
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val appName = context.getString(R.string.app_name)

        compose.onNodeWithContentDescription(appName).assertExists()
        // The wordmark is "Attendance"; if it were exposed as text it would satisfy tests that wait
        // for the app bar title before the app has been composed.
        compose.onNodeWithText(context.getString(R.string.splash_wordmark_title)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.splash_wordmark_eyebrow)).assertDoesNotExist()
    }
}
