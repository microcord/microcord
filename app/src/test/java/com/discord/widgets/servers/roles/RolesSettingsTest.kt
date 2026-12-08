package com.discord.widgets.servers.roles

import com.discord.R
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.api.role.GuildRole
import com.discord.api.role.GuildRoleColors
import com.discord.models.guild.Guild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RolesSettingsTest {
    private fun role(id: Long, position: Int, permissions: Long = 0L) =
        GuildRole(position, "r$id", id, 0, false, permissions, false, false, null, null, null)

    @Test
    fun positionUpdatesSendOnlyMovedRolesLowestFirst() {
        val everyone = role(1, 0)
        val a = role(10, 3)
        val b = role(11, 2)
        val c = role(12, 1)
        // c dragged to the top: c=3, a=2, b=1, @everyone unchanged.
        assertEquals(
            listOf(11L to 1, 10L to 2, 12L to 3),
            RolesSettingsList.positionUpdates(listOf(c, a, b, everyone)),
        )
        assertEquals(emptyList<Pair<Long, Int>>(), RolesSettingsList.positionUpdates(listOf(a, b, c, everyone)))
    }

    @Test
    fun onlyRolesBelowTheHighestAreEditable() {
        val guild = Guild(id = 1L, ownerId = 99L)
        val roles = listOf(role(10, 3), role(11, 2), role(12, 1))
        val model = RolesSettingsList.Model(guild, role(1, 0), roles, emptyMap(), true, owner = false, highestRole = roles[1])
        assertTrue(model.locked(roles[0]))
        assertTrue(model.locked(roles[1]))
        assertFalse(model.locked(roles[2]))
        assertEquals(2, model.firstEditableIndex(roles))
        assertEquals(0, model.copy(owner = true).firstEditableIndex(roles))
    }

    @Test
    fun specFollowsGuildFeatures() {
        fun flags(features: Set<GuildFeature>) =
            RolesSettingsPermissions.guildPermissionSpec(features).flatMap { s -> s.permissions.map { it.flag } }
        val plain = flags(emptySet())
        assertFalse(Permission.VIEW_GUILD_ANALYTICS in plain)
        assertFalse(Permission.MANAGE_OFFICIAL_MESSAGES in plain)
        assertFalse(Permission.REQUEST_TO_SPEAK in plain)
        assertEquals(Permission.ADMINISTRATOR, plain.last())
        val community = flags(setOf(GuildFeature.COMMUNITY, GuildFeature.VERIFIED))
        assertTrue(Permission.VIEW_GUILD_ANALYTICS in community)
        assertTrue(Permission.MANAGE_OFFICIAL_MESSAGES in community)
        assertTrue(Permission.REQUEST_TO_SPEAK in community)
        assertEquals(plain.size + 3, community.size)
    }

    @Test
    fun searchMatchesTitlesAndDropsEmptySections() {
        val spec = RolesSettingsPermissions.guildPermissionSpec(emptySet())
        val titles = mapOf(R.string.ban_members to "Ban Members", R.string.manage_roles to "Manage Roles")
        val result = RolesSettingsPermissions.filterSpec(spec, "  BAN") { titles[it] ?: "other" }
        assertEquals(listOf(R.string.role_permissions_section_membership), result.map { it.title })
        assertEquals(listOf(Permission.BAN_MEMBERS), result.single().permissions.map { it.flag })
        assertEquals(spec, RolesSettingsPermissions.filterSpec(spec, "") { titles[it] ?: "other" })
    }

    @Test
    fun permissionRowsLockWhatTheUserCannotGrantOrWouldLose() {
        val edited = role(10, 1, Permission.MANAGE_ROLES or Permission.KICK_MEMBERS)
        val model = RolesSettingsPermissions.Model(
            role = edited,
            features = emptySet(),
            locked = false,
            owner = false,
            myPermissions = Permission.MANAGE_ROLES or Permission.KICK_MEMBERS,
            myOtherPermissions = Permission.KICK_MEMBERS,
            holdsRole = true,
        )
        assertTrue(model.disabled(Permission.BAN_MEMBERS)) // not held
        assertTrue(model.disabled(Permission.MANAGE_ROLES)) // only this role grants it
        assertFalse(model.disabled(Permission.KICK_MEMBERS)) // another role grants it too
        assertFalse(model.copy(holdsRole = false).disabled(Permission.MANAGE_ROLES))
        assertFalse(model.copy(owner = true).disabled(Permission.BAN_MEMBERS))
        assertTrue(model.copy(owner = true, locked = true).disabled(Permission.KICK_MEMBERS))
        assertFalse(model.copy(myPermissions = Permission.ADMINISTRATOR, myOtherPermissions = Permission.ADMINISTRATOR).disabled(Permission.BAN_MEMBERS))
    }

    @Test
    fun displayDraftBuildsRnSaveBody() {
        val draft = RolesSettingsEditRole.Draft("Mods", 0x112233, null, hoist = true, mentionable = false)
        val solid = draft.body(10)
        assertEquals(10L, solid.id)
        assertEquals("Mods", solid.name)
        assertEquals(0x112233, solid.color)
        assertEquals(GuildRoleColors(0x112233, null, null), solid.colors)
        assertEquals(true, solid.hoist)
        assertEquals(false, solid.mentionable)
        assertNull(solid.permissions)
        assertNull(solid.position)

        val gradient = draft.withColors(listOf(0xAA0000, 0x00BB00))
        assertEquals(0xAA0000, gradient.color)
        assertEquals(GuildRoleColors(0xAA0000, 0x00BB00, null), gradient.body(10).colors)
        assertEquals(draft.copy(color = 0), gradient.withColors(listOf(0, 0)).copy(name = "Mods"))
    }
}
