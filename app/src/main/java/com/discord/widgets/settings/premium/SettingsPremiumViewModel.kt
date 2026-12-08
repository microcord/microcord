package com.discord.widgets.settings.premium

import com.discord.app.AppViewModel
import com.discord.models.domain.ModelEntitlement
import com.discord.models.domain.ModelGuildBoostSlot
import com.discord.models.domain.ModelPaymentSource
import com.discord.models.domain.ModelSubscription
import com.discord.models.domain.billing.ModelInvoicePreview
import com.discord.models.domain.premium.SubscriptionPlanType
import com.discord.stores.StoreEntitlements
import com.discord.stores.StoreGuildBoost
import com.discord.stores.StorePaymentSources
import com.discord.stores.StoreSubscriptions
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.ui
import rx.Observable

/** Complete 126.21 premium-screen state projection, without billing-client operations. */
class SettingsPremiumViewModel(
    storeObservable: Observable<StoreState>,
) : AppViewModel<SettingsPremiumViewModel.ViewState>(ViewState.Loading) {

    sealed class InvoicePreviewFetch {
        data class Invoice(val modelInvoicePreview: ModelInvoicePreview?) : InvoicePreviewFetch()
        data object Error : InvoicePreviewFetch()
    }

    data class StoreState(
        val paymentSourcesState: StorePaymentSources.PaymentSourcesState,
        val subscriptionsState: StoreSubscriptions.SubscriptionsState,
        val entitlementState: StoreEntitlements.State,
        val guildBoostState: StoreGuildBoost.State,
        val currentInvoicePreviewFetch: InvoicePreviewFetch,
        val renewalInvoicePreviewFetch: InvoicePreviewFetch,
    )

    sealed class ViewState {
        data object Loading : ViewState()
        data object Failure : ViewState()

        data class Loaded(
            val premiumSubscription: ModelSubscription?,
            val paymentSources: List<ModelPaymentSource>,
            val isBusy: Boolean,
            val entitlements: List<ModelEntitlement>,
            val guildSubscriptions: Map<Long, ModelGuildBoostSlot>,
            val hasAnyGuildBoosts: Boolean,
            val renewalInvoicePreview: ModelInvoicePreview?,
            val currentInvoicePreview: ModelInvoicePreview?,
            val pastDueGracePeriodDays: Int,
        ) : ViewState()
    }

    init {
        storeObservable
            .computationLatest()
            .ui(this)
            .subscribe { updateViewState(viewStateFor(it)) }
    }

    fun markBusy() {
        (viewState as? ViewState.Loaded)?.let { updateViewState(it.copy(isBusy = true)) }
    }

    companion object {
        private const val PREMIUM_APPLICATION_ID = 521842831262875670L
        private val GUILD_PLAN_IDS = setOf(
            SubscriptionPlanType.PREMIUM_GUILD_MONTH.planId,
            SubscriptionPlanType.PREMIUM_GUILD_3_MONTH.planId,
            SubscriptionPlanType.PREMIUM_GUILD_6_MONTH.planId,
            SubscriptionPlanType.PREMIUM_GUILD_YEAR.planId,
        )

        internal fun viewStateFor(state: StoreState): ViewState {
            val paymentSources = state.paymentSourcesState as? StorePaymentSources.PaymentSourcesState.Loaded
            val subscriptions = state.subscriptionsState as? StoreSubscriptions.SubscriptionsState.Loaded
            val entitlements = state.entitlementState as? StoreEntitlements.State.Loaded
            val guildBoosts = state.guildBoostState as? StoreGuildBoost.State.Loaded
            val renewalInvoice = state.renewalInvoicePreviewFetch as? InvoicePreviewFetch.Invoice
            val currentInvoice = state.currentInvoicePreviewFetch as? InvoicePreviewFetch.Invoice

            if (
                paymentSources != null && subscriptions != null && entitlements != null &&
                guildBoosts != null && renewalInvoice != null && currentInvoice != null
            ) {
                val subscription = subscriptions.premiumSubscription
                return ViewState.Loaded(
                    premiumSubscription = subscription,
                    paymentSources = paymentSources.paymentSources,
                    isBusy = false,
                    entitlements = entitlements.ownedEntitlements[PREMIUM_APPLICATION_ID].orEmpty(),
                    guildSubscriptions = guildBoosts.boostSlotMap,
                    hasAnyGuildBoosts = subscription?.hasAnyOfPlans(GUILD_PLAN_IDS) == true,
                    renewalInvoicePreview = renewalInvoice.modelInvoicePreview,
                    currentInvoicePreview = currentInvoice.modelInvoicePreview,
                    pastDueGracePeriodDays = pastDueGracePeriodDays(subscription),
                )
            }

            return if (
                state.paymentSourcesState is StorePaymentSources.PaymentSourcesState.Failure ||
                state.subscriptionsState is StoreSubscriptions.SubscriptionsState.Failure ||
                state.guildBoostState is StoreGuildBoost.State.Failure ||
                state.renewalInvoicePreviewFetch is InvoicePreviewFetch.Error
            ) ViewState.Failure else ViewState.Loading
        }

        internal fun pastDueGracePeriodDays(subscription: ModelSubscription?): Int =
            if (subscription != null && !subscription.isMobileManaged() && !subscription.paymentSourceId.isNullOrBlank()) 7 else 3
    }
}
