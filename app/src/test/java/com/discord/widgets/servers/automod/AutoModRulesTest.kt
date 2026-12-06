package com.discord.widgets.servers.automod

import com.discord.api.guild.automod.AutoModAction
import com.discord.api.guild.automod.AutoModRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoModRulesTest {
    @Test
    fun keywordsSplitOnCommasAndLinesAndRegexesOnLinesOnly() {
        assertEquals(listOf("cat", "dog", "tiger*"), AutoModRules.parseKeywords(" dog, cat\ntiger* ,, dog \n"))
        assertEquals(listOf("a{1,3}", "b+"), AutoModRules.parseRegexes("a{1,3}\n\n b+ \na{1,3}"))
    }

    @Test
    fun anEditOmitsTheTriggerTypeAndResponsesKeepTheirOrder() {
        val rule = AutoModRule(
            name = " Rule ",
            triggerType = AutoModRule.TRIGGER_KEYWORD,
            actions = listOf(
                AutoModAction(AutoModAction.USER_COMMUNICATION_DISABLED),
                AutoModAction(AutoModAction.FLAG_TO_CHANNEL),
                AutoModAction(AutoModAction.BLOCK_MESSAGE),
            ),
        )

        val created = AutoModRules.body(rule, isNew = true)
        assertEquals(AutoModRule.TRIGGER_KEYWORD, created.triggerType)
        assertEquals("Rule", created.name)
        assertEquals(
            listOf(AutoModAction.BLOCK_MESSAGE, AutoModAction.FLAG_TO_CHANNEL, AutoModAction.USER_COMMUNICATION_DISABLED),
            created.actions.map { it.type },
        )
        assertEquals(emptyList<Long>(), created.exemptRoles)
        assertNull(AutoModRules.body(rule, isNew = false).triggerType)
    }
}
