package com.discord.widgets.chat.list.actions

import com.discord.api.message.embed.EmbedAuthor
import com.discord.api.message.embed.EmbedField
import com.discord.api.message.embed.EmbedFooter
import com.discord.api.message.embed.EmbedType
import com.discord.api.message.embed.MessageEmbed
import org.junit.Assert.assertEquals
import org.junit.Test

class EmbedCopyTextTest {
    @Test
    fun copiesTheEmbedTextInRenderOrderSkippingBlanks() {
        val embed = MessageEmbed(
            title = "Title",
            type = EmbedType.RICH,
            description = " ",
            url = null,
            timestamp = null,
            color = null,
            footer = EmbedFooter("Footer", null, null),
            image = null,
            thumbnail = null,
            video = null,
            provider = null,
            author = EmbedAuthor("Author", null, null, null),
            fields = listOf(EmbedField("Name", "Value", false)),
        )
        assertEquals("Author\nTitle\nName\nValue\nFooter", embed.copyText())
    }
}
