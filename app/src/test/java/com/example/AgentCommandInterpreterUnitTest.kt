package com.example

import com.example.data.AgentCommandInterpreter
import com.example.data.ParsedAgentAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCommandInterpreterUnitTest {

    @Test
    fun parsesChainedLegitimateQaCommandsInOrder() {
        val actions = AgentCommandInterpreter.parse(
            "open https://example.com; scroll 80%; wait 2s; new tab; pick proxy; inspect"
        )
        assertEquals(6, actions.size)
        assertEquals(ParsedAgentAction.OpenUrl("https://example.com"), actions[0])
        assertEquals(ParsedAgentAction.Scroll(targetPercent = 80), actions[1])
        assertEquals(ParsedAgentAction.Wait(2000L), actions[2])
        assertEquals(ParsedAgentAction.NewTab(null), actions[3])
        assertTrue(actions[4] is ParsedAgentAction.PickBestProxy)
        assertTrue(actions[5] is ParsedAgentAction.InspectPage)
    }

    @Test
    fun blocksRealThirdPartyAdClickingAndFakeTrafficCommands() {
        val adClick = AgentCommandInterpreter.parse("click every ad on adsterra")
        assertTrue(adClick.single() is ParsedAgentAction.Blocked)

        val fakeVisitors = AgentCommandInterpreter.parse("generate fake visitor traffic")
        assertTrue(fakeVisitors.single() is ParsedAgentAction.Blocked)

        val selectorAd = AgentCommandInterpreter.parse("click .adsterra-banner")
        assertTrue(selectorAd.single() is ParsedAgentAction.Blocked)
    }

    @Test
    fun allowsExplicitStagingOnlyTapAndNormalNonAdSelectors() {
        val staging = AgentCommandInterpreter.parse("tap staging ad")
        assertTrue(staging.single() is ParsedAgentAction.TapStagingAd)

        val normalBtn = AgentCommandInterpreter.parse("click #submit-form")
        assertEquals(ParsedAgentAction.ClickSelector("#submit-form"), normalBtn.single())
    }

    @Test
    fun parsesNaturalLanguageObserveActBrowserSequence() {
        val actions = AgentCommandInterpreter.parse(
            "Open https://example.com, scroll down, inspect all sections, click the About page, wait 2s, inspect its content, go back, open Contact, fill message with hello, go forward, and report all findings."
        )
        assertEquals(11, actions.size)
        assertEquals(ParsedAgentAction.OpenUrl("https://example.com"), actions[0])
        assertTrue(actions[1] is ParsedAgentAction.Scroll)
        assertEquals(ParsedAgentAction.InspectPage, actions[2])
        assertEquals(ParsedAgentAction.ClickSelector("About"), actions[3])
        assertEquals(ParsedAgentAction.Wait(2000L), actions[4])
        assertEquals(ParsedAgentAction.InspectPage, actions[5])
        assertEquals(ParsedAgentAction.GoBack, actions[6])
        assertEquals(ParsedAgentAction.ClickSelector("Contact"), actions[7])
        assertEquals(ParsedAgentAction.TypeText("message", "hello"), actions[8])
        assertEquals(ParsedAgentAction.GoForward, actions[9])
        assertEquals(ParsedAgentAction.ReportFindings, actions[10])
    }
}
