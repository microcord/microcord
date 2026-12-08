package com.discord.widgets.servers.community

import com.discord.api.channel.Channel
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.app.AppViewModel
import com.discord.models.guild.Guild
import com.discord.models.user.MeUser
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreChannels
import com.discord.stores.StoreGuilds
import com.discord.stores.StorePermissions
import com.discord.stores.StoreStream
import com.discord.stores.StoreUser
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import rx.Observable
import rx.subjects.BehaviorSubject
import rx.subjects.PublishSubject

/**
 * Manticord: the modern screen edits a [Draft] and saves it from the toolbar, as React Native's
 * `GuildSettingsModalCommunity` does; the legacy screen saves each pick straight away.
 */
class WidgetServerSettingsCommunityOverviewViewModel(
    private val guildId: Long,
    storeStateObservable: Observable<StoreState> = observeStoreState(guildId),
    private val updateGuild: (Long, RestAPIParams.UpdateGuild) -> Observable<com.discord.api.guild.Guild>? =
        { id, params -> RestAPI.apiOrNull?.updateGuild(id, params) },
    private val disableCommunityRequest: (Long, RestAPIParams.DisableCommunity) ->
    Observable<com.discord.api.guild.Guild>? = { id, params -> RestAPI.apiOrNull?.disableCommunity(id, params) },
) : AppViewModel<WidgetServerSettingsCommunityOverviewViewModel.ViewState>(ViewState.Uninitialized) {

    sealed class StoreState {
        object Invalid : StoreState()

        data class Valid(
            val guild: Guild,
            val me: MeUser,
            val permissions: Long?,
            val rulesChannel: Channel?,
            val updatesChannel: Channel?,
        ) : StoreState()
    }

    /** A picked channel, with the name the selector returned so it can be shown before saving. */
    data class PickedChannel(val id: Long, val name: String)

    /** Unsaved edits; `null` leaves the guild's own value in place. */
    data class Draft(
        val rulesChannel: PickedChannel? = null,
        val updatesChannel: PickedChannel? = null,
        val preferredLocale: String? = null,
    ) {
        /** Drops every edit the guild already has, so a saved value stops counting as a change. */
        fun prune(guild: Guild) = Draft(
            rulesChannel?.takeIf { it.id != guild.rulesChannelId },
            updatesChannel?.takeIf { it.id != guild.publicUpdatesChannelId },
            preferredLocale?.takeIf { it != guild.preferredLocale },
        )

        /** The PATCH body carrying only what changed, or `null` when nothing did. */
        fun toUpdate(guild: Guild): RestAPIParams.UpdateGuild? {
            val changes = prune(guild)
            return if (changes == Draft()) {
                null
            } else {
                RestAPIParams.UpdateGuild(
                    rulesChannelId = changes.rulesChannel?.id,
                    publicUpdatesChannelId = changes.updatesChannel?.id,
                    preferredLocale = changes.preferredLocale,
                )
            }
        }
    }

    sealed class ViewState {
        object Uninitialized : ViewState()
        object Invalid : ViewState()
        data class Loaded(
            val guild: Guild,
            val rulesChannel: Channel?,
            val updatesChannel: Channel?,
            val isAdmin: Boolean = false,
            val draft: Draft = Draft(),
            val submitting: Boolean = false,
        ) : ViewState() {
            val hasChanges: Boolean get() = draft.toUpdate(guild) != null
            val preferredLocale: String? get() = draft.preferredLocale ?: guild.preferredLocale
        }
        data class DisableCommunityLoading(val isLoading: Boolean) : ViewState()
    }

    sealed class Event {
        object DisableCommunitySuccess : Event()
        object SaveSuccess : Event()
        object Error : Event()
    }

    private val eventSubject = PublishSubject.create<Event>()
    private val draftSubject = BehaviorSubject.create(Draft())
    private val submittingSubject = BehaviorSubject.create(false)

    init {
        Observable.combineLatest(
            storeStateObservable.computationLatest(),
            draftSubject,
            submittingSubject,
        ) { storeState, draft, submitting ->
            when (val state = toViewState(storeState)) {
                is ViewState.Loaded -> state.copy(draft = draft.prune(state.guild), submitting = submitting)
                else -> state
            }
        }.ui(this).subscribe { updateViewState(it) }
    }

    fun edit(transform: (Draft) -> Draft) {
        draftSubject.onNext(transform(draftSubject.value ?: Draft()))
    }

    fun discardChanges() = draftSubject.onNext(Draft())

    /** Saves the modern screen's draft in one PATCH. */
    fun saveDraft() {
        val loaded = viewState as? ViewState.Loaded ?: return
        if (loaded.submitting) return
        val body = loaded.draft.toUpdate(loaded.guild) ?: return
        val request = updateGuild(guildId, body)
        if (request == null) {
            eventSubject.onNext(Event.Error)
            return
        }
        submittingSubject.onNext(true)
        request.restSubscribeOn().ui(this).appSubscribe(
            errorClass = WidgetServerSettingsCommunityOverviewViewModel::class.java,
            errorHandler = {
                submittingSubject.onNext(false)
                eventSubject.onNext(Event.Error)
            },
        ) {
            // The saved edits are pruned once GUILD_UPDATE reaches the store.
            submittingSubject.onNext(false)
            eventSubject.onNext(Event.SaveSuccess)
        }
    }

    fun observeEvents(): Observable<Event> = eventSubject

    fun saveRulesChannel(channelId: Long) = saveCommunityGuildSettings(
        RestAPIParams.UpdateGuild(rulesChannelId = channelId),
    )

    fun saveCommunityUpdatesChannel(channelId: Long) = saveCommunityGuildSettings(
        RestAPIParams.UpdateGuild(publicUpdatesChannelId = channelId),
    )

    fun saveLocale(locale: String) = saveCommunityGuildSettings(
        RestAPIParams.UpdateGuild(preferredLocale = locale),
    )

    /** Leaving Community also gives up Discovery and the two channels it required. */
    fun disableCommunity() {
        val loaded = viewState as? ViewState.Loaded ?: return
        updateViewState(ViewState.DisableCommunityLoading(true))
        val request = disableCommunityRequest(guildId, disableCommunityParams(loaded.guild))
        if (request == null) {
            handleGuildUpdateError()
            return
        }
        request.restSubscribeOn().ui(this).appSubscribe(
            errorClass = WidgetServerSettingsCommunityOverviewViewModel::class.java,
            errorHandler = { handleGuildUpdateError() },
        ) {
            updateViewState(ViewState.DisableCommunityLoading(false))
            eventSubject.onNext(Event.DisableCommunitySuccess)
        }
    }

    private fun saveCommunityGuildSettings(params: RestAPIParams.UpdateGuild) {
        val request = updateGuild(guildId, params)
        if (request == null) {
            handleGuildUpdateError()
            return
        }
        request.restSubscribeOn().ui(this).appSubscribe(
            errorClass = WidgetServerSettingsCommunityOverviewViewModel::class.java,
            errorHandler = { handleGuildUpdateError() },
        ) {
            eventSubject.onNext(Event.SaveSuccess)
        }
    }

    private fun handleGuildUpdateError() {
        updateViewState(ViewState.DisableCommunityLoading(false))
        eventSubject.onNext(Event.Error)
    }

    companion object {
        internal fun toViewState(storeState: StoreState): ViewState {
            val valid = storeState as? StoreState.Valid ?: return ViewState.Invalid
            val canManage = valid.guild.isOwner(valid.me.id) || PermissionUtils.canAndIsElevated(
                Permission.MANAGE_GUILD,
                valid.permissions,
                valid.me.mfaEnabled,
                valid.guild.mfaLevel,
            )
            return if (canManage) {
                ViewState.Loaded(
                    valid.guild,
                    valid.rulesChannel,
                    valid.updatesChannel,
                    isAdmin = valid.guild.isOwner(valid.me.id) ||
                        PermissionUtils.can(Permission.ADMINISTRATOR, valid.permissions),
                )
            } else {
                ViewState.Invalid
            }
        }

        internal fun disableCommunityParams(guild: Guild) = RestAPIParams.DisableCommunity(
            features = (guild.features - GuildFeature.COMMUNITY - GuildFeature.DISCOVERABLE).toList(),
        )

        fun observeStoreState(
            guildId: Long,
            storeGuilds: StoreGuilds = StoreStream.getGuilds(),
            storeChannels: StoreChannels = StoreStream.getChannels(),
            storePermissions: StorePermissions = StoreStream.getPermissions(),
            storeUsers: StoreUser = StoreStream.getUsers(),
        ): Observable<StoreState> = storeGuilds.observeGuild(guildId).switchMap { guild ->
            if (guild == null) {
                Observable.just(StoreState.Invalid)
            } else {
                Observable.combineLatest(
                    storeUsers.observeMe(),
                    storePermissions.observePermissionsForGuild(guildId),
                    storeChannels.observeChannel(guild.rulesChannelId ?: 0L),
                    storeChannels.observeChannel(guild.publicUpdatesChannelId ?: 0L),
                ) { me, permissions, rulesChannel, updatesChannel ->
                    StoreState.Valid(guild, me, permissions, rulesChannel, updatesChannel)
                }
            }
        }
    }
}
