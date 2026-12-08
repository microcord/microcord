package com.discord.widgets.guilds.profile

import com.discord.widgets.guilds.profile.WidgetGuildProfileSheetViewModel.Actions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row visibility of the modern server sheet, against RN `GuildActionSheetActions`. */
class GuildProfileSheetModernRowsTest {
    private val member = Actions(
        isUnread = false,
        canManageChannels = false,
        canManageEvents = false,
        canChangeNickname = true,
        nick = null,
        guildAvatar = null,
        isAllowDMChecked = true,
        isAllowMessageRequestsChecked = true,
        hideMutedChannels = false,
        canLeaveGuild = true,
        isDeveloper = false,
        username = "user",
        isMuted = false,
        isCommunity = false,
        showAllChannels = true,
        canReportRaid = false,
        hasOnboardingPrompts = false,
        canUseIncidentActions = false,
        isUnderLockdown = false,
    )

    private fun rows(actions: Actions, hasIcon: Boolean = false, hasBanner: Boolean = false) =
        WidgetGuildProfileSheetViewModel.modernRows(actions, hasIcon, hasBanner)

    @Test
    fun `plain member sees only always-present rows and leave server`() {
        val rows = rows(member)
        assertFalse(rows.markAsReadEnabled)
        assertFalse(rows.channelsAndRoles)
        assertFalse(rows.createChannelAndCategory)
        assertFalse(rows.createEvent)
        assertFalse(rows.showAllChannels)
        assertFalse(rows.reportRaid)
        assertFalse(rows.securityActions)
        assertTrue(rows.leaveServer)
        assertFalse(rows.developer)
        assertTrue(rows.allowMessageRequestsEnabled)
        assertTrue(rows.allowMessageRequestsChecked)
    }

    @Test
    fun `unread enables mark as read and community adds channel rows`() {
        val rows = rows(member.copy(isUnread = true, isCommunity = true))
        assertTrue(rows.markAsReadEnabled)
        assertTrue(rows.channelsAndRoles)
        assertTrue(rows.showAllChannels)
    }

    @Test
    fun `manage permissions add the create rows`() {
        assertTrue(rows(member.copy(canManageChannels = true)).createChannelAndCategory)
        assertFalse(rows(member.copy(canManageChannels = true)).createEvent)
        assertTrue(rows(member.copy(canManageEvents = true)).createEvent)
    }

    @Test
    fun `moderators get security actions in place of leave server`() {
        val moderator = rows(member.copy(canUseIncidentActions = true, canReportRaid = true))
        assertTrue(moderator.securityActions)
        assertTrue(moderator.reportRaid)
        assertFalse(moderator.leaveServer)
        val owner = rows(member.copy(canLeaveGuild = false))
        assertFalse(owner.leaveServer)
        assertFalse(owner.securityActions)
    }

    @Test
    fun `message requests follow the direct message switch`() {
        val dmsOff = rows(member.copy(isAllowDMChecked = false))
        assertFalse(dmsOff.allowMessageRequestsEnabled)
        assertFalse(dmsOff.allowMessageRequestsChecked)
        assertFalse(rows(member.copy(isAllowMessageRequestsChecked = false)).allowMessageRequestsChecked)
    }

    @Test
    fun `developer mode gates copy rows and image links need an image`() {
        assertEquals(false, rows(member, hasIcon = true, hasBanner = true).copyIconLink)
        val dev = member.copy(isDeveloper = true)
        assertTrue(rows(dev).developer)
        assertFalse(rows(dev).copyIconLink)
        assertFalse(rows(dev).copyBannerLink)
        assertTrue(rows(dev, hasIcon = true).copyIconLink)
        assertTrue(rows(dev, hasBanner = true).copyBannerLink)
    }
}
