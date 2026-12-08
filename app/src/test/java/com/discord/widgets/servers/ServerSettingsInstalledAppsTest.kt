package com.discord.widgets.servers

import com.discord.api.application.Application
import com.discord.models.domain.ModelGuildIntegration
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerSettingsInstalledAppsTest {

    @Test
    fun `lists discord integrations with an application once each in api order`() {
        val integrations = listOf(
            integration(1, ModelGuildIntegration.TYPE_DISCORD, app(100)),
            integration(2, ModelGuildIntegration.TYPE_TWITCH, null),
            integration(3, ModelGuildIntegration.TYPE_DISCORD, null),
            integration(4, ModelGuildIntegration.TYPE_DISCORD, app(200)),
            integration(5, ModelGuildIntegration.TYPE_DISCORD, app(100)),
            // A Twitch row never counts as an app, even if it somehow carried one.
            integration(6, ModelGuildIntegration.TYPE_YOUTUBE, app(300)),
        )

        val apps = WidgetServerSettingsIntegrations.installedApps(integrations)

        // Application 100 keeps its first position but its latest integration, as desktop's map does.
        assertEquals(listOf(5L, 4L), apps.map { it.id })
    }

    private fun app(id: Long) = Application(
        id = id,
        name = "app-$id",
        description = null,
        splash = null,
        coverImage = null,
        icon = null,
        thirdPartySkus = null,
        deeplinkUri = null,
        type = null,
        guildId = null,
        team = null,
    )

    private fun integration(id: Long, type: String, application: Application?) = ModelGuildIntegration(
        id = id,
        name = "integration-$id",
        type = type,
        enabled = true,
        syncing = false,
        roleId = 0,
        enableEmoticons = false,
        expireBehavior = 0,
        expireGracePeriod = 0,
        user = null,
        account = null,
        syncedAt = null,
        subscriberCount = 0,
        application = application,
    )
}
