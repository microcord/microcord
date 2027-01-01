package com.discord.widgets.settings

import com.discord.api.user.UserProfile
import com.discord.app.AppViewModel
import com.discord.models.presence.Presence
import com.discord.models.user.MeUser
import com.discord.stores.StoreStream
import com.discord.utilities.rx.ui
import com.discord.utilities.user.UserUtils.isStaff
import com.discord.widgets.user.presence.ModelRichPresence
import com.discord.widgets.user.profile.UserProfileHeaderViewModel
import rx.Observable
import rx.subjects.BehaviorSubject

/** Shorthand so the explicit type arguments on the header combine below stay readable. */
private typealias ViewStateOfHeader = UserProfileHeaderViewModel.ViewState

/**
 * State for the user-settings root screen (`WidgetSettings`).
 *
 * Reference: `com.discord.widgets.settings.SettingsViewModel`, whose `StoreState` combines
 * `StoreUser`, `StoreGuilds`, `StoreUserPresence`, `StoreOutboundPromotions`,
 * `StoreNotificationUpsells`, `StoreExperiments` and `StoreSubscriptions` through the
 * `ObservationDeck`. Four of those seven stores do not exist in this project yet, so the fields they
 * feed are sourced from the constructor instead of being silently dropped:
 *
 * - `promoCount` (`StoreOutboundPromotions`) — [promoCountSource], default `0`.
 * - `showRoleSubscriptionsButton` (`StoreSubscriptions.getSubscriptions()` filtered by
 *   `isActiveGuildSubscription`) — [hasActiveGuildSubscriptionSource], default `false`.
 * - `pushNotificationUpsellDismissed` (`StoreNotificationUpsells`) — held in memory here, so
 *   [dismissPushNotificationUpsell] works for the session but does not survive process death.
 * - `refreshSubscriptions()` (`StoreSubscriptions.fetchSubscriptions()`) — no-op.
 *
 * The screen additionally renders `UserProfileHeaderView`. The reference feeds it from
 * `UserProfileHeaderViewModel.observeViewState()`; that class is a data-only shell in this project
 * and is owned by the `widgets/user` slice, so the header state is assembled here from the same
 * stores (`StoreUser`, `StoreUserProfile`, `StoreUserPresence`, `StoreUserSettings`,
 * `StoreAccessibility`) rather than being hardcoded. Move it when the real view model lands.
 */
class SettingsViewModel(
    storeStateObservable: Observable<StoreState> = observeStoreState(),
    private val profileHeaderStateObservable: Observable<UserProfileHeaderViewModel.ViewState> =
        observeProfileHeaderState(),
) : AppViewModel<SettingsViewModel.ViewState>(ViewState.Uninitialized) {

    data class StoreState(
        val meUser: MeUser,
        val isStaffOrAlpha: Boolean,
        val presence: Presence?,
        val promoCount: Int,
        val pushNotificationUpsellDismissed: Boolean,
        val hasActiveGuildSubscription: Boolean,
    )

    sealed class ViewState {
        object Uninitialized : ViewState()

        data class Loaded(
            val meUser: MeUser,
            val isStaffOrAlpha: Boolean,
            val presence: Presence?,
            val promoCount: Int,
            val pushNotificationUpsellDismissed: Boolean,
            val showRoleSubscriptionsButton: Boolean,
        ) : ViewState()
    }

    /** Toggled by a banner press on the profile header; reference: `UserProfileHeaderViewModel`. */
    private val allowAnimationInReducedMotion = BehaviorSubject.create(false)

    init {
        storeStateObservable
            .distinctUntilChanged()
            .ui(this)
            .subscribe { handleStoreState(it) }
    }

    fun observeProfileHeaderViewState(): Observable<UserProfileHeaderViewModel.ViewState> =
        // The result type is pinned explicitly: the lambda only ever produces `ViewState.Loaded`,
        // and `rx.Observable` is a Java type, so an inferred `Observable<Loaded>` would not be
        // assignable to the declared `Observable<ViewState>`.
        Observable.combineLatest<ViewStateOfHeader, Boolean, ViewStateOfHeader>(
            profileHeaderStateObservable,
            allowAnimationInReducedMotion,
        ) { state, allowAnimation ->
            when (state) {
                is UserProfileHeaderViewModel.ViewState.Loaded ->
                    state.copy(allowAnimationInReducedMotion = allowAnimation)
                UserProfileHeaderViewModel.ViewState.Uninitialized -> state
            }
        }.distinctUntilChanged()

    /** What the account is doing right now, as its profile shows it. */
    fun observeRichPresence(): Observable<ModelRichPresence?> = ModelRichPresence.resolve(
        observeViewState().map { (it as? ViewState.Loaded)?.presence }.distinctUntilChanged(),
    )

    fun dismissPushNotificationUpsell() = StoreStream.getNotificationUpsells().dismissPushNotificationsUpsell()

    /** Reference: `UserProfileHeaderViewModel.toggleAllowAnimationInReducedMotion()`. */
    fun toggleAllowAnimationInReducedMotion() =
        allowAnimationInReducedMotion.onNext(!(allowAnimationInReducedMotion.value ?: false))

    /**
     * Reference re-fetches the user's subscriptions whenever the settings tab is selected, so the
     * Nitro rows and the role-subscription entry reflect a fresh server state. `StoreSubscriptions`
     * does not exist yet; this stays a no-op until it does.
     */
    fun refreshSubscriptions() = Unit

    private fun handleStoreState(storeState: StoreState) = updateViewState(
        ViewState.Loaded(
            meUser = storeState.meUser,
            isStaffOrAlpha = storeState.isStaffOrAlpha,
            presence = storeState.presence,
            promoCount = storeState.promoCount,
            pushNotificationUpsellDismissed = storeState.pushNotificationUpsellDismissed,
            showRoleSubscriptionsButton = storeState.hasActiveGuildSubscription,
        ),
    )

    companion object {
        private fun observeSelfPresence(userId: Long): Observable<Presence> {
            val store = StoreStream.getPresences()
            return Observable.combineLatest(
                store.observePresenceForUser(userId),
                store.observeLocalPresence(),
            ) { remote, local -> remote ?: local }.distinctUntilChanged()
        }

        fun observeStoreState(
            promoCountSource: Observable<Int> = Observable.just(0),
            hasActiveGuildSubscriptionSource: Observable<Boolean> = Observable.just(false),
        ): Observable<StoreState> = StoreStream.getUsers().observeMe().switchMap { meUser ->
            Observable.combineLatest(
                observeSelfPresence(meUser.id),
                promoCountSource,
                hasActiveGuildSubscriptionSource,
                StoreStream.getNotificationUpsells().observePushNotificationUpsellDismissed(),
            ) { presence, promoCount, hasActiveGuildSubscription, upsellDismissed ->
                StoreState(
                    meUser = meUser,
                    isStaffOrAlpha = meUser.isStaff,
                    presence = presence,
                    promoCount = promoCount,
                    pushNotificationUpsellDismissed = upsellDismissed,
                    hasActiveGuildSubscription = hasActiveGuildSubscription,
                )
            }
        }

        fun observeProfileHeaderState(): Observable<UserProfileHeaderViewModel.ViewState> {
            val users = StoreStream.getUsers()
            val settings = StoreStream.getUserSettings()
            val accessibility = StoreStream.getAccessibility()
            return users.observeMe().switchMap { meUser ->
                // Badges live on the profile, not the user, so the header renders empty until it
                // is fetched. Cached afterwards, so re-opening settings does not re-request.
                StoreStream.getUserProfiles().fetchProfileIfMissing(meUser.id)
                Observable.combineLatest(
                    // Account scope: the unscoped profile is whichever was fetched last, so a
                    // server profile seen in that server would otherwise show its banner here.
                    StoreStream.getUserProfiles().observeUserProfile(meUser.id, null),
                    observeSelfPresence(meUser.id),
                    settings.observeIsAnimatedEmojisEnabled(),
                    accessibility.observeReducedMotionEnabled(),
                    accessibility.observeSyncProfileThemeWithUserTheme(),
                ) { profile: UserProfile, presence: Presence, animatedEmojis: Boolean, reducedMotion: Boolean, syncTheme: Boolean ->
                    UserProfileHeaderViewModel.ViewState.Loaded(
                        user = meUser,
                        banner = meUser.banner,
                        bannerColorHex = meUser.bannerColor,
                        guildMember = null,
                        guildMembersForAka = emptyList(),
                        presence = presence,
                        streamContext = null,
                        userProfile = profile,
                        isMeUserPremium = meUser.premiumTier != com.discord.api.premium.PremiumTier.NONE,
                        isMeUserVerified = meUser.isVerified,
                        allowAnimatedEmojis = animatedEmojis,
                        showPresence = true,
                        // This header is a summary; avatar and banner are edited in the profile screen.
                        editable = false,
                        reducedMotionEnabled = reducedMotion,
                        allowAnimationInReducedMotion = false,
                        isMe = true,
                        syncProfileThemeWithUserTheme = syncTheme,
                    )
                }
            }
        }
    }
}
