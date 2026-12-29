package com.aiverse.feature.agent.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageMetaTest {

    @Test
    fun metaJson_roundTripsTitle() {
        val meta = injectedMetaJson("/review branch")
        assertEquals("/review branch", parseInjectedTitle(meta))
    }

    @Test
    fun metaJson_keepsTrimmedTitleAndDropsBlank() {
        assertEquals("/init", parseInjectedTitle(injectedMetaJson("  /init  ")))
        assertNull(injectedMetaJson("   "))
        assertNull(parseInjectedTitle(null))
        assertNull(parseInjectedTitle(""))
    }

    @Test
    fun parseTitle_ignoresMalformedOrMissingMetadata() {
        assertNull(parseInjectedTitle("not json"))
        assertNull(parseInjectedTitle("""{"other":1}"""))
        assertNull(parseInjectedTitle("""{"injected":{"title":"  "}}"""))
    }

    @Test
    fun preview_collapsesOnlyLongPromptsWithBlankLine() {
        assertNull(injectedPromptPreview("one\ntwo\nthree\nfour"))
        assertEquals(
            "First paragraph.",
            injectedPromptPreview("First paragraph.\n\nSecond.\nThird.\nFourth.\nFifth.")
        )
    }

    @Test
    fun preview_isNullWhenLongBodyHasNoParagraphBreak() {
        assertNull(injectedPromptPreview("one\ntwo\nthree\nfour\nfive"))
    }

    @Test
    fun metaJson_keepsLongSlashCommandUntruncated() {
        val command = "/pdf-report " + "a4 ".repeat(120)
        val title = parseInjectedTitle(injectedMetaJson(command))
        assertEquals(command.trim(), title)
    }

    @Test
    fun restoreText_returnsSlashCommandAndBlankForOtherInjectedPrompts() {
        assertEquals("/review branch", injectedRestoreText("/review branch"))
        assertEquals("", injectedRestoreText("Explain selected code"))
        assertNull(injectedRestoreText(null))
        assertNull(injectedRestoreText("   "))
    }
}
