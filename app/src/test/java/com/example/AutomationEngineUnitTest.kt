package com.example

import com.example.data.SecurityGuards
import com.example.data.local.AutomationRepository
import com.example.model.AutomationActionType
import com.example.model.AutomationStep
import com.example.model.AutomationStepCodec
import com.example.model.SelectorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomationEngineUnitTest {

    @Test
    fun `steps JSON codec roundtrips all action types accurately`() {
        val steps = AutomationActionType.entries.mapIndexed { idx, type ->
            AutomationStep(
                id = "step-$idx",
                actionType = type,
                label = "Label ${type.name}",
                url = "https://example.com/$idx",
                timeoutSeconds = 12 + idx,
                waitUntilLoaded = idx % 2 == 0,
                delayMs = 500L + idx * 100L,
                scrollDistancePx = 300 + idx * 50,
                scrollSpeedMs = 400 + idx * 20,
                selectorType = SelectorType.entries[idx % SelectorType.entries.size],
                selectorValue = "#btn-$idx",
                confirmClick = idx % 2 == 1,
                screenshotLabel = "snap_$idx"
            )
        }

        val encoded = AutomationStepCodec.toJson(steps)
        val decoded = AutomationStepCodec.fromJson(encoded)

        assertEquals(AutomationActionType.entries.size, decoded.size)
        steps.forEachIndexed { idx, expected ->
            val actual = decoded[idx]
            assertEquals(expected.actionType, actual.actionType)
            assertEquals(expected.label, actual.label)
            assertEquals(expected.url, actual.url)
            assertEquals(expected.timeoutSeconds, actual.timeoutSeconds)
            assertEquals(expected.waitUntilLoaded, actual.waitUntilLoaded)
            assertEquals(expected.delayMs, actual.delayMs)
            assertEquals(expected.scrollDistancePx, actual.scrollDistancePx)
            assertEquals(expected.scrollSpeedMs, actual.scrollSpeedMs)
            assertEquals(expected.selectorType, actual.selectorType)
            assertEquals(expected.selectorValue, actual.selectorValue)
            assertEquals(expected.confirmClick, actual.confirmClick)
            assertEquals(expected.screenshotLabel, actual.screenshotLabel)
        }
    }

    @Test
    fun `default built-in profiles cover all QA workflows including ad placement QA`() {
        val presets = AutomationRepository.defaultBuiltInProfiles()
        val names = presets.map { it.name }.toSet()

        assertTrue(names.contains("Homepage QA"))
        assertTrue(names.contains("Login Page QA"))
        assertTrue(names.contains("Navigation QA"))
        assertTrue(names.contains("Form Testing"))
        assertTrue(names.contains("Scroll Testing"))
        assertTrue(names.contains("Custom Testing"))
        assertTrue(names.contains("Ad Click & Placement QA"))
        assertTrue(presets.all { it.steps.isNotEmpty() && it.isBuiltIn })
    }

    @Test
    fun `security guards block third-party ad requests while permitting authorized test websites`() {
        assertTrue(SecurityGuards.isBlockedAdRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"))
        assertTrue(SecurityGuards.isBlockedAdRequest("https://googleads.g.doubleclick.net/aclk?sa=L"))
        assertFalse(SecurityGuards.isBlockedAdRequest("https://example.com/login"))
        assertFalse(SecurityGuards.isBlockedAdRequest(SecurityGuards.SAFE_SANDBOX_ASSET_URL))
        assertTrue(SecurityGuards.validateTargetUrl("https://example.com/form").isValid)
        assertFalse(SecurityGuards.validateTargetUrl("http://169.254.169.254/latest/meta-data").isValid)
    }
}
