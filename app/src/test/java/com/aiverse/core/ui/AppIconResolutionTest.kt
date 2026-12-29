package com.aiverse.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.aiverse.core.theme.ThemeIconEntry
import com.aiverse.core.theme.THEME_ICON_KEYS
import com.aiverse.core.theme.ThemeIconSet
import com.aiverse.core.theme.ThemePackAssetReader
import compose.icons.FeatherIcons
import compose.icons.feathericons.Activity
import compose.icons.feathericons.ArrowDown
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.CheckCircle
import compose.icons.feathericons.Edit3
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MessageSquare
import compose.icons.feathericons.PlayCircle
import compose.icons.feathericons.Search
import compose.icons.feathericons.Star
import compose.icons.feathericons.Trash2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconResolutionTest {
    private val slot = ThemeIconEntry(tint = Color(0xFF111111))
    private val glyph = ThemeIconEntry(tint = Color(0xFF222222))
    private val fallback = ThemeIconEntry(tint = Color(0xFF333333))

    private val icons = ThemeIconSet(
        entries = mapOf("settings.general" to slot),
        glyphs = mapOf("search" to glyph, ThemePackAssetReader.GLYPH_FALLBACK_KEY to fallback)
    )

    @Test
    fun slotKeyOverridesGlyphAndFallback() {
        assertEquals(slot, selectThemeIconEntry(icons, "settings.general", "search"))
        assertEquals(glyph, selectThemeIconEntry(icons, "settings.other", "search"))
        assertEquals(fallback, selectThemeIconEntry(icons, "settings.other", "trash-2"))
        assertNull(selectThemeIconEntry(ThemeIconSet(), "settings.general", "search"))
    }

    @Test
    fun settingsProviderAndWebServerIconKeysAreThemeable() {
        assertTrue("settings.searchProvider" in THEME_ICON_KEYS)
        assertTrue("settings.webServer" in THEME_ICON_KEYS)
    }

    @Test
    fun issue919ActionIconKeysAreThemeable() {
        val keys = listOf(
            "chat.webSearch",
            "chat.moreTools",
            "chat.stop",
            "terminal.fontImport",
            "terminal.fontDelete",
            "file.clipboardCut",
            "file.cut",
            "file.properties",
            "viewer.properties",
            "git.issuesMore",
            "git.issuesSort",
            "git.prSort",
            "git.issueCloseCompleted",
            "git.issueCloseNotPlanned"
        )
        keys.forEach { assertTrue("$it 应登记为可覆盖位置键", it in THEME_ICON_KEYS) }
    }

    @Test
    fun explicitTintWinsThenBitmapKeepsOriginalColors() {
        val caller = Color(0xFF444444)
        val role = Color(0xFF555555)
        assertEquals(slot.tint, resolveThemeIconTint(slot, hasBitmap = true, role, caller))
        assertEquals(Color.Unspecified, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = true, role, caller))
        assertEquals(role, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = false, role, caller))
        assertEquals(caller, resolveThemeIconTint(ThemeIconEntry(), hasBitmap = false, null, caller))
        assertEquals(caller, resolveThemeIconTint(null, hasBitmap = false, null, caller))
    }

    @Test
    fun featherVectorsResolveToNormalizedGlyphNames() {
        assertEquals("search", themeGlyphId(FeatherIcons.Search))
        assertEquals("trash-2", themeGlyphId(FeatherIcons.Trash2))
        val custom = ImageVector.Builder(
            name = "Search",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).build()
        assertNull(themeGlyphId(custom))
    }

    @Test
    fun themeCoveredActionIconsResolveToFeatherGlyphNames() {
        assertEquals("activity", themeGlyphId(FeatherIcons.Activity))
        assertEquals("arrow-down", themeGlyphId(FeatherIcons.ArrowDown))
        assertEquals("arrow-up", themeGlyphId(FeatherIcons.ArrowUp))
        assertEquals("check-circle", themeGlyphId(FeatherIcons.CheckCircle))
        assertEquals("edit-3", themeGlyphId(FeatherIcons.Edit3))
        assertEquals("globe", themeGlyphId(FeatherIcons.Globe))
        assertEquals("menu", themeGlyphId(FeatherIcons.Menu))
        assertEquals("message-square", themeGlyphId(FeatherIcons.MessageSquare))
        assertEquals("play-circle", themeGlyphId(FeatherIcons.PlayCircle))
        assertEquals("star", themeGlyphId(FeatherIcons.Star))
    }

    @Test
    fun lucideSupplementIconsResolveToGlyphNamesAndRegistry() {
        val expected = mapOf(
            "pin" to LucideIcons.Pin,
            "pin-off" to LucideIcons.PinOff,
            "sparkles" to LucideIcons.Sparkles,
            "badge-check" to LucideIcons.BadgeCheck,
            "atom" to LucideIcons.Atom,
            "clipboard-paste" to LucideIcons.ClipboardPaste,
            "lightbulb" to LucideIcons.Lightbulb,
            "megaphone" to LucideIcons.Megaphone,
            "octagon-alert" to LucideIcons.OctagonAlert,
            "construction" to LucideIcons.Construction
        )
        expected.forEach { (name, icon) ->
            assertEquals(icon, featherIcon(name))
            assertEquals(name, themeGlyphId(icon))
        }
        assertEquals(LucideIcons.PinOff, featherIcon("PinOff"))
        assertNull(featherIcon("not-an-icon"))
    }
}
