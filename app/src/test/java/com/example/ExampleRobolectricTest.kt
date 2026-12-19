package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.PreferencesManager
import com.example.data.model.QueryType
import com.example.data.model.WindowSizePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// Robolectric's SDK 36 runtime is not available in the current test setup.
// SDK 35 exercises these resource and preference tests without requiring API 36.
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Dominion Ask AI", appName)
    }

    @Test
    fun `verify preferences manager defaults`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesManager(context)
        assertEquals(60, prefs.bubbleSizeDp)
        assertEquals(90, prefs.bubbleOpacityPercent)
        assertEquals("gemini-3.8-flash", prefs.geminiModel)
        assertEquals(WindowSizePreset.MEDIUM, prefs.windowPreset)
    }

    @Test
    fun `visible and invisible interface mode persists independently`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = PreferencesManager(context)
        assertTrue(first.isInterfaceVisible)
        first.isInterfaceVisible = false
        assertFalse(first.isInterfaceVisible)
        assertFalse(first.interfaceVisibleFlow.value)

        val restored = PreferencesManager(context)
        assertFalse(restored.isInterfaceVisible)
        restored.isInterfaceVisible = true
        assertTrue(PreferencesManager(context).isInterfaceVisible)
    }

    @Test
    fun `verify query type display names`() {
        assertEquals("Screen Reading", QueryType.SCREEN.displayName)
        assertEquals("Audio Listening", QueryType.AUDIO.displayName)
        assertEquals("Screen & Audio", QueryType.SCREEN_AND_AUDIO.displayName)
    }
}
