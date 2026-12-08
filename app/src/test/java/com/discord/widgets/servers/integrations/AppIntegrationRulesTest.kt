package com.discord.widgets.servers.integrations

import com.discord.api.commands.ApplicationCommandIndexCommand
import com.discord.api.commands.ApplicationCommandPermission
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_CHANNEL
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_ROLE
import com.discord.api.commands.ApplicationCommandPermission.Companion.TYPE_USER
import com.discord.restapi.RestAPIParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app integration page's command permission rules, after the desktop client's. */
class AppIntegrationRulesTest {
    private val guild = 100L
    private val everyone = ApplicationCommandPermission(guild, TYPE_ROLE, true)
    private val allChannels = ApplicationCommandPermission(guild - 1, TYPE_CHANNEL, true)

    @Test
    fun defaultsFillInOnlyWhatIsMissing() {
        assertEquals(listOf(everyone, allChannels), AppIntegrationRules.withDefaults(guild, emptyList()))
        val denied = everyone.copy(permission = false)
        assertEquals(listOf(denied, allChannels), AppIntegrationRules.withDefaults(guild, listOf(denied)))
    }

    @Test
    fun requestDropsDefaultsThatStillAllow() {
        val role = ApplicationCommandPermission(7, TYPE_ROLE, false)
        val request = AppIntegrationRules.toRequest(guild, listOf(everyone, allChannels.copy(permission = false), role))
        assertEquals(
            listOf(
                RestAPIParams.ApplicationCommandPermissions.Permission("99", TYPE_CHANNEL, false),
                RestAPIParams.ApplicationCommandPermissions.Permission("7", TYPE_ROLE, false),
            ),
            request.permissions,
        )
    }

    @Test
    fun lockoutFollowsUserThenRolesThenEveryone() {
        val me = 5L
        fun can(vararg permissions: ApplicationCommandPermission, ownerOrAdmin: Boolean = false) =
            AppIntegrationRules.canUseCommands(guild, ownerOrAdmin, me, listOf(7L, 8L), permissions.toList())

        assertTrue(can())
        assertFalse(can(everyone.copy(permission = false)))
        assertTrue(can(everyone.copy(permission = false), ownerOrAdmin = true))
        // One allowed role is enough; only denied roles lock out, whatever @everyone says.
        assertTrue(can(ApplicationCommandPermission(7, TYPE_ROLE, false), ApplicationCommandPermission(8, TYPE_ROLE, true)))
        assertFalse(can(everyone, ApplicationCommandPermission(7, TYPE_ROLE, false)))
        // A user overwrite wins over the roles.
        assertTrue(can(ApplicationCommandPermission(7, TYPE_ROLE, false), ApplicationCommandPermission(me, TYPE_USER, true)))
        assertFalse(can(everyone, ApplicationCommandPermission(me, TYPE_USER, false)))
    }

    @Test
    fun editsReplaceRemoveAndAppendAllows() {
        val role = ApplicationCommandPermission(7, TYPE_ROLE, true)
        val list = listOf(everyone, role)
        assertEquals(listOf(everyone, role.copy(permission = false)), AppIntegrationRules.set(list, role, false))
        assertEquals(listOf(everyone), AppIntegrationRules.remove(list, role))
        assertEquals(
            list + ApplicationCommandPermission(9, TYPE_CHANNEL, true),
            AppIntegrationRules.add(list, listOf(TYPE_ROLE to 7L, TYPE_CHANNEL to 9L)),
        )
    }

    @Test
    fun targetsSortLikeDesktop() {
        fun target(type: Int, id: Long, name: String, canWrite: Boolean = true, position: Int = 0) =
            AppIntegrationRules.Target(ApplicationCommandPermission(id, type, true), name, canWrite, position)

        val sorted = AppIntegrationRules.sortTargets(
            guild,
            listOf(
                target(TYPE_CHANNEL, 50, "general"),
                target(TYPE_USER, 3, "zed"),
                target(TYPE_ROLE, 7, "low", position = 1),
                target(TYPE_CHANNEL, guild - 1, "All Channels"),
                target(TYPE_USER, 4, "amy"),
                target(TYPE_USER, 6, "boss", canWrite = false),
                target(TYPE_ROLE, 8, "high", position = 5),
                target(TYPE_ROLE, guild, "@everyone"),
            ),
        )
        assertEquals(
            listOf("@everyone", "high", "low", "boss", "amy", "zed", "All Channels", "general"),
            sorted.map { it.name },
        )
    }

    @Test
    fun commandsListGuildUsableOnesContextMenusFirst() {
        fun command(id: Long, name: String, type: Int = 1, app: Long = 1, integrationTypes: List<Int>? = null, contexts: List<Int>? = null) =
            ApplicationCommandIndexCommand(id = id, type = type, applicationId = app, name = name, integrationTypes = integrationTypes, contexts = contexts)

        val visible = AppIntegrationRules.visibleCommands(
            1,
            listOf(
                command(1, "zeta"),
                command(2, "alpha"),
                command(3, "Report", type = 3),
                command(4, "userOnly", integrationTypes = listOf(1)),
                command(5, "dmOnly", contexts = listOf(1, 2)),
                command(6, "other", app = 2),
                command(7, "Info", type = 2, integrationTypes = listOf(0, 1), contexts = listOf(0)),
            ),
        )
        assertEquals(listOf("Info", "Report", "alpha", "zeta"), visible.map { it.name })
    }

    @Test
    fun grantedCountTreatsAdministratorAsEverything() {
        val flags = listOf(1L, 2L, 4L, 8L)
        assertEquals(2, AppIntegrationRules.grantedCount(1L or 4L or 64L, flags, 32L))
        assertEquals(4, AppIntegrationRules.grantedCount(32L, flags, 32L))
    }

    @Test
    fun addSheetSearchDropsPrefixesAndNarrowsAt() {
        val candidates = listOf(
            AppIntegrationAddSheet.Candidate(TYPE_ROLE, guild, "@everyone", true),
            AppIntegrationAddSheet.Candidate(TYPE_ROLE, 7, "Moderators", true),
            AppIntegrationAddSheet.Candidate(TYPE_USER, 3, "Wumpus Nick", true, secondary = "wumpus"),
        )
        val roles = AppIntegrationAddSheet.MODE_ROLES_AND_MEMBERS
        assertEquals(listOf("Moderators"), AppIntegrationAddSheet.filter(candidates, "mod", roles).map { it.name })
        assertEquals(listOf("@everyone", "Wumpus Nick"), AppIntegrationAddSheet.filter(candidates, "@", roles).map { it.name })
        assertEquals(listOf("Wumpus Nick"), AppIntegrationAddSheet.filter(candidates, "@wumpus", roles).map { it.name })
        val channels = listOf(AppIntegrationAddSheet.Candidate(TYPE_CHANNEL, 9, "general", true))
        assertEquals(1, AppIntegrationAddSheet.filter(channels, "#gen", AppIntegrationAddSheet.MODE_CHANNELS).size)
    }
}
