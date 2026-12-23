package com.discord.widgets.chat.list.adapter

import com.discord.R
import com.discord.api.message.GuildSpaceData
import com.discord.api.message.GuildSpaceData.Leaderboard
import com.discord.models.message.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuildSpaceNoticeTest {
    private val winner = Leaderboard(1, 3, 42, 18, secondaryValue = 127_500_000)

    @Test fun gameTimeUsesMillisecondsAndNeverWrapsAtMidnight() {
        assertEquals(R.string.guild_space_winner, winner.template())
        assertEquals("35h 25m", winner.gameTime())
        assertEquals("59m", winner.copy(secondaryValue = 3_599_999).gameTime())
        assertEquals("1h 0m", winner.copy(stat = 1, value = 3_600_000, secondaryValue = null).gameTime())
        assertEquals("0m", winner.copy(value = -1, secondaryValue = 0).gameTime())
    }

    @Test fun startAndLeadChangeUseTheCorrectSubjectAndStat() {
        val start = winner.copy(event = 2)
        assertEquals(R.string.guild_space_start_time, start.copy(stat = 1).template())
        assertEquals(R.string.guild_space_start_days, start.copy(stat = 2).template())
        assertEquals(R.string.guild_space_start_games, start.template())
        val change = winner.copy(event = 3, secondaryUserId = 88)
        assertEquals(R.string.guild_space_lead_changed, change.template())
        assertEquals(listOf(42L, 88L), GuildSpaceData(leaderboard = change).participantIds())
        assertNull(winner.copy(event = 0).template())
        assertNull(winner.copy(stat = 4).template())
        assertNull(winner.copy(userId = null).template())
        assertNull(winner.copy(value = null).template())
    }

    @Test fun moderationMessagesAreDistinctAndUnknownTypesDoNotImplyAnAction() {
        assertEquals(
            listOf(R.string.system_report_deleted, R.string.system_report_timeout, R.string.system_report_kicked,
                R.string.system_report_banned, R.string.system_report_resolved),
            (58..62).map { Message(1, type = it).noticeTemplate() },
        )
        assertNull(Message(1, type = 999).noticeTemplate())
    }
}
