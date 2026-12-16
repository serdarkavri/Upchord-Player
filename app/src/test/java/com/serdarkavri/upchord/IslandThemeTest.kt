package com.serdarkavri.upchord

import com.serdarkavri.upchord.data.settings.IslandConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class IslandThemeTest {
    @Test
    fun retiredExpressivePlusReadsAsExpressive() {
        assertEquals(IslandConfig.STYLE_EXPRESSIVE, IslandConfig.normalizeStyle(IslandConfig.STYLE_EXPRESSIVE_PLUS))
    }

    @Test
    fun theFourThemesStayAsTheyAre() {
        listOf(
            IslandConfig.STYLE_BLACK,
            IslandConfig.STYLE_PLAIN,
            IslandConfig.STYLE_EXPRESSIVE,
            IslandConfig.STYLE_GLASS,
        ).forEach { assertEquals(it, IslandConfig.normalizeStyle(it)) }
    }

    @Test
    fun anUnknownThemeFallsBackToGeneral() {
        assertEquals(IslandConfig.STYLE_BLACK, IslandConfig.normalizeStyle(42))
    }
}
