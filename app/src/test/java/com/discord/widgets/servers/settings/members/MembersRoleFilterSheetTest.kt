package com.discord.widgets.servers.settings.members

import com.discord.api.role.GuildRole
import org.junit.Assert.assertEquals
import org.junit.Test

class MembersRoleFilterSheetTest {

    private fun role(id: Long, position: Int) =
        GuildRole(position, "r$id", id, 0, false, 0L, false, false, null, null, null, null)

    @Test
    fun `everyone leads, then roles highest first`() {
        val guildId = 100L
        val roles = listOf(role(1, 1), role(guildId, 0), role(3, 5), role(2, 3))

        val ordered = MembersRoleFilterSheet.orderedRoles(guildId, roles).map { it.id }

        assertEquals(listOf(guildId, 3L, 2L, 1L), ordered)
    }
}
