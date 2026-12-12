package com.discord.models.domain

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultLocaleTest {
    @Test
    fun systemLocalesNormalizeLikeReactNative() {
        fun map(tag: String) = ModelUserSettings.closestSupportedLocale(Locale.forLanguageTag(tag))
        assertEquals("tr", map("tr-TR"))
        assertEquals("en-GB", map("en-GB"))
        assertEquals("en-US", map("en-AU"))
        assertEquals("pt-BR", map("pt-PT"))
        assertEquals("zh-TW", map("zh-TW"))
        assertEquals("zh-TW", map("zh-Hant-HK"))
        assertEquals("zh-CN", map("zh-HK"))
        assertEquals("en-US", map("nb-NO"))
        assertEquals("en-US", map("id-ID"))
        assertEquals("en-US", map("he-IL"))
    }
}
