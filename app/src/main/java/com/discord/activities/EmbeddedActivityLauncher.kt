package com.discord.activities

import android.content.Context
import android.content.Intent
import com.discord.R
import com.discord.app.AppToast
import com.discord.models.commands.ApplicationCommand
import com.discord.stores.StoreStream

object EmbeddedActivityLauncher {
    const val PRIMARY_ENTRY_POINT_COMMAND_TYPE = 4
    const val DISCORD_LAUNCH_ACTIVITY_HANDLER = 2

    fun isPrimaryEntryPoint(command: ApplicationCommand) =
        command.type == PRIMARY_ENTRY_POINT_COMMAND_TYPE || command.handler == DISCORD_LAUNCH_ACTIVITY_HANDLER

    /** Voice cards can outlive their activity while the participant list is being updated. */
    fun joinVoiceActivity(context: Context, channelId: Long, applicationId: Long) {
        val store = StoreStream.getEmbeddedActivities()
        if (store.getEmbeddedActivities()[channelId]?.containsKey(applicationId) != true) {
            AppToast.show(context, R.string.embedded_activities_invite_activity_ended)
            return
        }
        // READY can carry only a summary. The channel launch resolves the instance in that case.
        val instance = store.getInstancesForChannel(channelId)[applicationId]
        launch(context, applicationId, channelId, instance?.compositeInstanceId)
    }

    @JvmStatic
    fun launch(
        context: Context,
        applicationId: Long,
        channelId: Long? = null,
        instanceId: String? = null,
        customId: String? = null,
        referrerId: String? = null,
    ) {
        context.startActivity(
            Intent(context, EmbeddedActivityActivity::class.java)
                .putExtra(EmbeddedActivityActivity.EXTRA_APPLICATION_ID, applicationId)
                .putExtra(EmbeddedActivityActivity.EXTRA_CHANNEL_ID, channelId ?: 0L)
                .putExtra(EmbeddedActivityActivity.EXTRA_INSTANCE_ID, instanceId)
                .putExtra(EmbeddedActivityActivity.EXTRA_CUSTOM_ID, customId)
                .putExtra(EmbeddedActivityActivity.EXTRA_REFERRER_ID, referrerId),
        )
    }
}
