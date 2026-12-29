package com.example.data

sealed interface ParsedAgentAction {
    data class OpenUrl(val url: String) : ParsedAgentAction
    data class NewTab(val url: String? = null) : ParsedAgentAction
    data class SwitchTab(val tabNumber: Int? = null) : ParsedAgentAction
    data class Scroll(val targetPercent: Int?, val deltaPercent: Int? = null) : ParsedAgentAction
    data class Wait(val durationMs: Long) : ParsedAgentAction
    data object InspectPage : ParsedAgentAction
    data object ReloadPage : ParsedAgentAction
    data object GoBack : ParsedAgentAction
    data object GoForward : ParsedAgentAction
    data class ClickSelector(val selector: String) : ParsedAgentAction
    data class TypeText(val selector: String, val text: String) : ParsedAgentAction
    data object ReportFindings : ParsedAgentAction
    data object TapStagingAd : ParsedAgentAction
    data object PickBestProxy : ParsedAgentAction
    data object CheckAllProxies : ParsedAgentAction
    data object RotateProxy : ParsedAgentAction
    data class SetAdGuard(val enabled: Boolean) : ParsedAgentAction
    data class SetRotatePerTab(val enabled: Boolean) : ParsedAgentAction
    data class StartAgentLoops(val url: String? = null, val loops: Int = 2) : ParsedAgentAction
    data object StartStudioAutomation : ParsedAgentAction
    data class ControlAction(val action: String) : ParsedAgentAction
    data object ShowStatus : ParsedAgentAction
    data object ShowHelp : ParsedAgentAction
    data class Blocked(val reason: String) : ParsedAgentAction
    data class Unknown(val rawSegment: String) : ParsedAgentAction
}

object AgentCommandInterpreter {

    private val POLICY_BLOCKED_PHRASES = listOf(
        "adsterra",
        "adsense",
        "click ad",
        "click ads",
        "click every ad",
        "tap ad",
        "tap real ad",
        "auto click ad",
        "fake visitor",
        "fake traffic",
        "artificial impression",
        "ad impression",
        "ad revenue",
        "ad refresh loop",
        "bypass captcha",
        "captcha bypass",
        "anti-bot",
        "evade bot"
    )

    private val DOMAIN_OR_URL_REGEX = Regex(
        """((?:https?://|local://)[^\s,;]+|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+(?:/[^\s,;]*)?)"""
    )
    private val INT_REGEX = Regex("""\b(\d+)\b""")

    private val MULTI_CLAUSE_SPLIT_REGEX = Regex(
        """\s*(?:;|\n|\bthen\b|&&|,\s*(?:and\s+)?(?=(?:open|visit|load|scroll|wait|sleep|inspect|check|find|extract|click|tap|press|type|fill|go\s+back|back|go\s+forward|forward|reload|refresh|close|report|new\s+tab|switch|pick|pause|resume|stop)\b)|\band\s+(?=(?:open|visit|load|scroll|wait|sleep|inspect|check|find|extract|click|tap|press|type|fill|go\s+back|back|go\s+forward|forward|reload|refresh|close|report)\b))\s*""",
        RegexOption.IGNORE_CASE
    )

    fun parse(rawInput: String): List<ParsedAgentAction> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()

        val segments = trimmed
            .split(MULTI_CLAUSE_SPLIT_REGEX)
            .map { it.trim().trimEnd('.', ',') }
            .filter { it.isNotEmpty() }

        return segments.map { parseSegment(it) }
    }

    private fun cleanClickableLabel(raw: String): String {
        var cleaned = raw.trim().trim('"', '\'', '`')
        cleaned = cleaned.replace(Regex("""^(?:the|on)\s+""", RegexOption.IGNORE_CASE), "")
        cleaned = cleaned.replace(Regex("""\s+(?:page|link|button|tab|menu|section)$""", RegexOption.IGNORE_CASE), "")
        return cleaned.trim().ifBlank { raw.trim() }
    }

    private fun parseSegment(segment: String): ParsedAgentAction {
        val lower = segment.lowercase().trim()

        // Allow explicit safe staging/mock tap command, block all real-ad / fraud phrases
        val isExplicitStagingTap = lower.contains("staging ad") ||
            lower.contains("mock ad") ||
            lower == "tap staging" ||
            lower == "staging click" ||
            lower == "test tap"

        if (!isExplicitStagingTap && POLICY_BLOCKED_PHRASES.any { lower.contains(it) }) {
            return ParsedAgentAction.Blocked(
                "Blocked: Real third-party ad clicking, Adsterra automation, fake traffic, and bot evasion are strictly prohibited. Use 'tap staging ad' on safe QA fixtures only."
            )
        }

        if (isExplicitStagingTap) {
            return ParsedAgentAction.TapStagingAd
        }

        return when {
            lower == "help" || lower == "?" || lower == "commands" -> ParsedAgentAction.ShowHelp
            lower == "status" || lower == "summary" -> ParsedAgentAction.ShowStatus

            lower.startsWith("report") || lower.contains("all findings") -> ParsedAgentAction.ReportFindings

            lower == "pause" || lower.startsWith("pause ") -> ParsedAgentAction.ControlAction("pause")
            lower == "resume" || lower.startsWith("resume ") -> ParsedAgentAction.ControlAction("resume")
            lower == "stop" || lower == "halt" || lower.contains("emergency stop") ||
                lower == "close browser" -> ParsedAgentAction.ControlAction("stop")

            lower == "reload" || lower == "refresh" || lower.startsWith("reload ") || lower.startsWith("refresh ") ->
                ParsedAgentAction.ReloadPage

            lower == "back" || lower == "go back" -> ParsedAgentAction.GoBack
            lower == "forward" || lower == "go forward" -> ParsedAgentAction.GoForward

            lower == "inspect" || lower == "audit" || lower == "scan" ||
                lower.contains("check page") || lower.contains("inspect ") ||
                lower.contains("extract ") || lower.contains("find links") ||
                lower.contains("find buttons") ->
                ParsedAgentAction.InspectPage

            lower.contains("check prox") || lower.contains("test prox") ||
                lower.contains("check all prox") || lower.contains("test bulk") ->
                ParsedAgentAction.CheckAllProxies

            lower.contains("pick proxy") || lower.contains("pick best") ||
                lower.contains("best proxy") || lower.contains("pick a proxy") ->
                ParsedAgentAction.PickBestProxy

            lower.contains("rotate proxy") || lower.contains("next proxy") ||
                lower.contains("change proxy") || lower.contains("switch proxy") ->
                ParsedAgentAction.RotateProxy

            lower.contains("ad guard on") || lower.contains("block ads on") ->
                ParsedAgentAction.SetAdGuard(true)
            lower.contains("ad guard off") || lower.contains("block ads off") ->
                ParsedAgentAction.SetAdGuard(false)

            lower.contains("tab proxy on") || lower.contains("rotate per tab on") ->
                ParsedAgentAction.SetRotatePerTab(true)
            lower.contains("tab proxy off") || lower.contains("rotate per tab off") ->
                ParsedAgentAction.SetRotatePerTab(false)

            lower.startsWith("new tab") || lower.startsWith("open tab") ||
                lower.startsWith("add tab") || lower.contains("alag tab") -> {
                val url = DOMAIN_OR_URL_REGEX.find(segment)?.groupValues?.get(1)
                ParsedAgentAction.NewTab(url)
            }

            lower.startsWith("switch tab") || lower == "next tab" || lower.matches(Regex("""tab\s+\d+""")) -> {
                val n = INT_REGEX.find(lower)?.groupValues?.get(1)?.toIntOrNull()
                ParsedAgentAction.SwitchTab(n)
            }

            lower.startsWith("start studio") || lower.startsWith("run studio") ||
                lower.startsWith("start automation") || lower.startsWith("run profile") ->
                ParsedAgentAction.StartStudioAutomation

            lower.startsWith("start agent") || lower.startsWith("run agent") ||
                lower.matches(Regex("""run\s+\d+\s+loops?.*""")) -> {
                val url = DOMAIN_OR_URL_REGEX.find(segment)?.groupValues?.get(1)
                val loops = Regex("""(\d+)\s*loops?""", RegexOption.IGNORE_CASE)
                    .find(segment)?.groupValues?.get(1)?.toIntOrNull()
                    ?: 2
                ParsedAgentAction.StartAgentLoops(url = url, loops = loops.coerceIn(1, 20))
            }

            lower.startsWith("scroll") -> {
                val pctMatch = INT_REGEX.find(lower)?.groupValues?.get(1)?.toIntOrNull()
                when {
                    pctMatch != null -> ParsedAgentAction.Scroll(targetPercent = pctMatch.coerceIn(0, 100))
                    lower.contains("top") || lower.contains("up") ->
                        ParsedAgentAction.Scroll(targetPercent = null, deltaPercent = -35)
                    lower.contains("bottom") ->
                        ParsedAgentAction.Scroll(targetPercent = 100)
                    else ->
                        ParsedAgentAction.Scroll(targetPercent = null, deltaPercent = 45)
                }
            }

            lower.startsWith("wait") || lower.startsWith("sleep") || lower.startsWith("dwell") -> {
                val num = INT_REGEX.find(lower)?.groupValues?.get(1)?.toLongOrNull() ?: 2L
                val ms = if (lower.contains("ms")) num else num * 1000L
                ParsedAgentAction.Wait(ms.coerceIn(200L, 30_000L))
            }

            lower.startsWith("type ") || lower.startsWith("fill ") -> {
                val fillMatch = Regex("""^(?:fill|enter)\s+(.+?)\s+(?:with|as|=)\s+(.+)$""", RegexOption.IGNORE_CASE).find(segment)
                val typeMatch = Regex("""^(?:type|enter)\s+['"]?(.+?)['"]?\s+(?:into|in)\s+(.+)$""", RegexOption.IGNORE_CASE).find(segment)
                when {
                    fillMatch != null -> ParsedAgentAction.TypeText(
                        selector = cleanClickableLabel(fillMatch.groupValues[1]),
                        text = fillMatch.groupValues[2].trim().trim('"', '\'')
                    )
                    typeMatch != null -> ParsedAgentAction.TypeText(
                        selector = cleanClickableLabel(typeMatch.groupValues[2]),
                        text = typeMatch.groupValues[1].trim().trim('"', '\'')
                    )
                    else -> ParsedAgentAction.Unknown(segment)
                }
            }

            lower.startsWith("click ") || lower.startsWith("tap ") -> {
                val rawTarget = segment.substringAfter(" ").trim()
                val selector = cleanClickableLabel(rawTarget)
                if (selector.isBlank()) {
                    ParsedAgentAction.Unknown(segment)
                } else {
                    val lowerSel = selector.lowercase()
                    if (lowerSel.contains("adsterra") || lowerSel.contains("adsense") ||
                        lowerSel == "ad" || lowerSel == "ads" || lowerSel.contains("banner-ad")
                    ) {
                        ParsedAgentAction.Blocked(
                            "Blocked: Clicking third-party ad selectors via command box is disallowed."
                        )
                    } else {
                        ParsedAgentAction.ClickSelector(selector)
                    }
                }
            }

            lower.startsWith("open ") || lower.startsWith("visit ") ||
                lower.startsWith("load ") || lower.startsWith("go to ") ||
                lower.startsWith("browse ") || lower.endsWith(" kholo") -> {
                val url = DOMAIN_OR_URL_REGEX.find(segment)?.groupValues?.get(1)
                if (url != null) {
                    ParsedAgentAction.OpenUrl(url)
                } else {
                    // e.g. "open Contact" or "open About" -> treat as accessible link/button click on active page
                    val rest = segment.substringAfter(" ").trim()
                    val label = cleanClickableLabel(rest)
                    if (label.isNotBlank() && !label.equals("website", true) && !label.equals("my website", true)) {
                        ParsedAgentAction.ClickSelector(label)
                    } else {
                        ParsedAgentAction.Unknown(segment)
                    }
                }
            }

            DOMAIN_OR_URL_REGEX.matches(segment) -> ParsedAgentAction.OpenUrl(segment)

            else -> ParsedAgentAction.Unknown(segment)
        }
    }

    fun helpText(): String =
        "Commands: open <url> | scroll down/up/<%> | click <selector or link text> | " +
            "fill <field> with <text> | inspect | back | forward | reload | wait <n>s | " +
            "pick proxy | check proxies | rotate proxy | start agent <url> <N> loops | stop"
}
