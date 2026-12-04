package com.discord.widgets.applicationdirectory

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.fragment.app.FragmentManager
import com.discord.R
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication.Companion.GUILD_INSTALL
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication.Companion.USER_INSTALL
import com.discord.api.permission.Permission
import com.discord.app.AppScreenRouter
import com.discord.dialogs.SelectorDialog
import com.discord.models.guild.Guild
import com.discord.stores.StoreStream
import com.discord.utilities.intent.ExternalUriPolicy
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.uri.UriHandler
import com.discord.widgets.auth.WidgetOauth2Authorize
import com.discord.widgets.notice.WidgetNoticeDialog
import java.io.Serializable

object ApplicationInstallCoordinator {
    data class InstallRequest(
        val applicationId: Long,
        val scopes: List<String>?,
        val permissions: String?,
        val integrationType: Int,
        val guildId: Long? = null,
    ) : Serializable {
        fun authorizeParameters(): Map<String, String> = buildMap {
            put("client_id", applicationId.toString())
            scopes?.let { put("scope", it.joinToString(" ")) }
            put("integration_type", integrationType.toString())
            put("internal_referrer", "true")
            permissions?.let { put("permissions", it) }
            guildId?.let {
                put("guild_id", it.toString())
                put("disable_guild_select", "true")
            }
        }

        fun authorizeUri(): Uri = WidgetOauth2Authorize.authorizeUri(authorizeParameters())
    }

    fun install(
        context: Context,
        fragmentManager: FragmentManager,
        application: ApplicationDirectoryApplication,
        oauthLauncher: ActivityResultLauncher<Intent>?,
    ) {
        application.customInstallUrl?.let { customUrl ->
            if (ExternalUriPolicy.isAllowed(customUrl)) UriHandler.handle(context, customUrl)
            else showMessage(context, fragmentManager, R.string.application_directory_install_url_invalid)
            return
        }
        val types = installTargets(application)
        if (types.isEmpty()) {
            showMessage(context, fragmentManager, R.string.application_directory_not_installable)
            return
        }
        val intent = WidgetApplicationInstall.options(application, types.map { installRequest(application, it) })
        if (oauthLauncher == null) {
            AppScreenRouter.launch(context, WidgetApplicationInstall::class.java, intent)
        } else {
            AppScreenRouter.launchForResult(context, oauthLauncher, WidgetApplicationInstall::class.java, intent)
        }
    }

    /**
     * Installs from a bare `oauth2/authorize?client_id=` link or an app link card: like Discord, it
     * reads how the application installs from its public profile, then runs [install].
     */
    fun install(context: Context, fragmentManager: FragmentManager, applicationId: Long) {
        val api = RestAPI.applicationDirectoryApiOrNull ?: return
        api.publicApplication(applicationId).restSubscribeOn().ui().appSubscribe(
            errorClass = ApplicationInstallCoordinator::class.java,
            context = context,
        ) { application -> install(context, fragmentManager, application, null) }
    }

    internal fun installTargets(application: ApplicationDirectoryApplication): List<Int> =
        listOf(USER_INSTALL, GUILD_INSTALL).filter(application.supportedIntegrationTypes::contains)

    internal fun eligibleGuilds(
        guilds: Collection<Guild>,
        guildPermissions: Map<Long, Long>,
        userId: Long,
    ): List<Guild> = guilds.filter { guild ->
        guild.ownerId == userId || guildPermissions[guild.id]?.let {
            it and (Permission.ADMINISTRATOR or Permission.MANAGE_GUILD) != 0L
        } == true
    }.sortedBy { it.name.lowercase() }

    internal fun installRequest(
        application: ApplicationDirectoryApplication,
        integrationType: Int,
    ): InstallRequest {
        val params = application.installParams(integrationType)
        return InstallRequest(application.id, params?.scopes, params?.permissions, integrationType)
    }

    internal fun selectTarget(
        context: Context,
        fragmentManager: FragmentManager,
        request: InstallRequest,
        oauthLauncher: ActivityResultLauncher<Intent>,
    ) {
        if (request.integrationType == USER_INSTALL) {
            WidgetOauth2Authorize.launch(context, oauthLauncher, request.authorizeUri())
            return
        }
        val guilds = eligibleGuilds(
            StoreStream.getGuilds().getGuilds().values,
            StoreStream.getPermissions().getGuildPermissions(),
            StoreStream.getUsers().getMe().id,
        )
        if (guilds.isEmpty()) {
            showMessage(context, fragmentManager, R.string.application_directory_no_eligible_guilds)
            return
        }
        SelectorDialog.show(
            fragmentManager,
            context.getString(R.string.application_directory_choose_guild),
            Array<CharSequence>(guilds.size) { guilds[it].name },
        ) { index ->
            val guild = guilds.getOrNull(index) ?: return@show
            WidgetOauth2Authorize.launch(context, oauthLauncher, request.copy(guildId = guild.id).authorizeUri())
        }
    }

    private fun showMessage(context: Context, fragmentManager: FragmentManager, message: Int) {
        WidgetNoticeDialog.Builder(context)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok)
            .setCancelable(true)
            .show(fragmentManager)
    }
}
