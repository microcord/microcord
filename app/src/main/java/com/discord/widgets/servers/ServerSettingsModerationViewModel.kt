package com.discord.widgets.servers

import com.discord.api.guild.GuildExplicitContentFilter
import com.discord.api.guild.GuildFeature
import com.discord.api.guild.GuildNsfwLevel
import com.discord.api.guild.GuildVerificationLevel
import com.discord.api.permission.Permission
import com.discord.api.user.NsfwAllowance
import com.discord.app.AppViewModel
import com.discord.models.guild.Guild
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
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
 * State for [WidgetServerSettingsModeration], matching its reference `Model`.
 *
 * Manticord: the modern screen edits a [Draft] and saves it from the toolbar, as React Native's
 * `GuildSettingsModalModeration` does; the legacy screen still writes each tap straight through.
 */
class ServerSettingsModerationViewModel(
    private val guildId: Long,
    storeStateObservable: Observable<StoreState> = observeStoreState(guildId),
    private val updateGuild: (Long, RestAPIParams.UpdateGuild) -> Observable<com.discord.api.guild.Guild>? =
        { id, params -> RestAPI.apiOrNull?.updateGuild(id, params) },
) : AppViewModel<ServerSettingsModerationViewModel.ViewState>(ViewState.Uninitialized) {

    data class StoreState(
        val guild: Guild?,
        val canManageServer: Boolean,
        val isNsfwAllowed: Boolean = true,
    )

    /** Unsaved edits; `null` leaves the guild's own value in place. */
    data class Draft(
        val verificationLevel: GuildVerificationLevel? = null,
        val explicitContentFilter: GuildExplicitContentFilter? = null,
        val ownerConfiguredContentLevel: GuildNsfwLevel? = null,
    ) {
        /** Drops every edit the guild already has, so a saved value stops counting as a change. */
        fun prune(guild: Guild) = Draft(
            verificationLevel.takeIf { it != guild.verificationLevel },
            explicitContentFilter.takeIf { it != guild.explicitContentFilter },
            ownerConfiguredContentLevel.takeIf {
                it != (guild.ownerConfiguredContentLevel ?: GuildNsfwLevel.DEFAULT)
            },
        )

        /** The PATCH body carrying only what changed, or `null` when nothing did. */
        fun toUpdate(guild: Guild): RestAPIParams.UpdateGuild? {
            val changes = prune(guild)
            return if (changes == Draft()) {
                null
            } else {
                RestAPIParams.UpdateGuild(
                    verificationLevel = changes.verificationLevel,
                    explicitContentFilter = changes.explicitContentFilter,
                    ownerConfiguredContentLevel = changes.ownerConfiguredContentLevel,
                )
            }
        }
    }

    sealed class ViewState {
        object Uninitialized : ViewState()
        object Unauthorized : ViewState()

        data class Loaded(
            val guild: Guild,
            val isNsfwAllowed: Boolean = true,
            val draft: Draft = Draft(),
            val submitting: Boolean = false,
        ) : ViewState() {
            val isCommunity: Boolean get() = guild.hasFeature(GuildFeature.COMMUNITY)

            val verificationLevel: GuildVerificationLevel
                get() = draft.verificationLevel ?: guild.verificationLevel
            val explicitContentFilter: GuildExplicitContentFilter
                get() = draft.explicitContentFilter ?: guild.explicitContentFilter
            val isAgeRestricted: Boolean
                get() = (draft.ownerConfiguredContentLevel ?: guild.ownerConfiguredContentLevel) ==
                    GuildNsfwLevel.AGE_RESTRICTED

            /** Discord's own rating overrides the owner's, and cannot be turned off from here. */
            val isAgeRestrictedByDiscord: Boolean
                get() = guild.nsfwLevel == GuildNsfwLevel.AGE_RESTRICTED &&
                    guild.ownerConfiguredContentLevel != GuildNsfwLevel.AGE_RESTRICTED

            val hasChanges: Boolean get() = draft.toUpdate(guild) != null
        }
    }

    sealed class Event {
        object Saved : Event()
        object Error : Event()
    }

    private val draftSubject = BehaviorSubject.create(Draft())
    private val submittingSubject = BehaviorSubject.create(false)
    private val eventSubject = PublishSubject.create<Event>()

    init {
        Observable.combineLatest(
            storeStateObservable.computationLatest().distinctUntilChanged(),
            draftSubject,
            submittingSubject,
        ) { storeState, draft, submitting ->
            when (val state = toViewState(storeState)) {
                is ViewState.Loaded -> state.copy(draft = draft.prune(state.guild), submitting = submitting)
                else -> state
            }
        }.distinctUntilChanged().ui(this).subscribe(::updateViewState)
    }

    fun observeEvents(): Observable<Event> = eventSubject

    fun edit(transform: (Draft) -> Draft) {
        draftSubject.onNext(transform(draftSubject.value ?: Draft()))
    }

    fun save() {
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
            errorClass = ServerSettingsModerationViewModel::class.java,
            errorHandler = {
                submittingSubject.onNext(false)
                eventSubject.onNext(Event.Error)
            },
        ) {
            // The guild store catches up through GUILD_UPDATE; dropping the draft now would flash
            // the old values until it does, so the saved edits are pruned away when it lands.
            submittingSubject.onNext(false)
            eventSubject.onNext(Event.Saved)
        }
    }

    companion object {
        internal fun toViewState(storeState: StoreState): ViewState {
            val guild = storeState.guild
            return if (guild == null || !storeState.canManageServer) {
                ViewState.Unauthorized
            } else {
                ViewState.Loaded(guild, storeState.isNsfwAllowed)
            }
        }

        fun observeStoreState(guildId: Long): Observable<StoreState> = Observable.combineLatest(
            StoreStream.getGuilds().observeGuild(guildId),
            StoreStream.getUsers().observeMe(),
            StoreStream.getPermissions().observePermissionsForGuild(guildId),
        ) { guild, meUser, guildPermissions ->
            StoreState(
                isNsfwAllowed = meUser.nsfwAllowance != NsfwAllowance.DISALLOWED,
                guild = guild,
                canManageServer = guild != null && (
                    guild.isOwner(meUser.id) ||
                        PermissionUtils.canAndIsElevated(
                            Permission.MANAGE_GUILD,
                            guildPermissions,
                            meUser.mfaEnabled,
                            guild.mfaLevel,
                        )
                    ),
            )
        }
    }
}
