package com.discord.widgets.home

import android.view.View
import android.view.ViewStub
import androidx.annotation.MainThread
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.user.NsfwAllowance
import com.discord.app.AppComponent
import com.discord.databinding.WidgetHomePanelCenterNsfwBinding
import com.discord.i18n.setI18nText
import com.discord.stores.StoreStream
import com.discord.utilities.drawable.getThemedDrawableRes
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import java.util.concurrent.TimeUnit
import rx.Observable
import rx.Subscription

/**
 * The age gate that covers the chat when an age-restricted channel is opened.
 *
 * It has two faces:
 *
 * * **Consent** — an adult (or unknown) account is asked to confirm. Accepting records the guild as
 *   agreed and reveals the chat; declining navigates away from the channel entirely, which is why
 *   the decline callback is the caller's business rather than this class's.
 * * **Blocked** — an account known to be under age ([NsfwAllowance.DISALLOWED]) cannot consent at
 *   all, so the confirm button is removed, the artwork becomes the failure illustration and the copy
 *   becomes the "you are too young" explanation with a support link.
 *
 * The layout lives behind a [ViewStub] and is only inflated the first time a gate is actually
 * needed; a user who never opens an age-restricted channel never pays for it.
 *
 * Hiding is delayed by [HIDE_DELAY_MILLIS] because the gate and the chat cross-fade: dropping the
 * gate instantly would show the chat underneath for a frame before the new channel had rendered.
 */
class WidgetHomePanelNsfw(private val appComponent: AppComponent) {

    private var binding: WidgetHomePanelCenterNsfwBinding? = null
    private var hidePanelSubscription: Subscription? = null

    @MainThread
    fun configureUI(
        guildId: Long,
        isChannelNsfw: Boolean,
        isNsfwUnconsented: Boolean,
        nsfwAllowed: NsfwAllowance?,
        viewStub: ViewStub?,
        onToggleNsfw: (Boolean) -> Unit,
        onDeny: (() -> Unit)? = null,
    ) {
        val blocked = nsfwAllowed == NsfwAllowance.DISALLOWED
        if (!isChannelNsfw || !(isNsfwUnconsented || blocked)) {
            val panel = binding ?: return
            if (!panel.root.isVisible || hidePanelSubscription?.isUnsubscribed == false) return
            Observable.timer(HIDE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                .ui(appComponent)
                .appSubscribe(
                    WidgetHomePanelNsfw::class.java,
                    subscriptionHandler = { hidePanelSubscription = it },
                ) { hide(panel, onToggleNsfw) }
            return
        }

        hidePanelSubscription?.unsubscribe()
        val panel = binding ?: viewStub?.inflate()?.let(::bindViews) ?: return
        with(panel) {
            homePanelCenterNsfwDeny.setOnClickListener {
                StoreStream.getGuildsNsfw().deny(guildId)
                onDeny?.invoke()
            }
            homePanelCenterNsfwConfirm.isVisible = !blocked
            homePanelCenterNsfwConfirm.setOnClickListener {
                if (blocked) return@setOnClickListener
                StoreStream.getGuildsNsfw().allow(guildId)
                hide(panel, onToggleNsfw)
            }
            homePanelCenterNsfwArt.setImageResource(
                if (blocked) R.drawable.img_age_gate_failure else root.getThemedDrawableRes(R.attr.img_chat_nsfw),
            )
            homePanelCenterNsfwDeny.setText(if (blocked) R.string.back else R.string.nsfw_decline)
            homePanelCenterNsfwTitle.setText(if (blocked) R.string.age_gate_nsfw_underage_header else R.string.nsfw_title)
            if (blocked) {
                homePanelCenterNsfwDescription.setI18nText(
                    R.string.age_gate_nsfw_underage_body,
                    "helpURL" to NSFW_HELP_ARTICLE_URL,
                )
            } else {
                homePanelCenterNsfwDescription.setText(R.string.age_gate_nsfw_description)
            }
            if (!root.isVisible) {
                root.isVisible = true
                onToggleNsfw(true)
            }
        }
    }

    fun dispatchApplyWindowInsets(insets: WindowInsetsCompat) {
        binding?.root?.let { ViewCompat.dispatchApplyWindowInsets(it, insets) }
    }

    private fun hide(panel: WidgetHomePanelCenterNsfwBinding, onToggleNsfw: (Boolean) -> Unit) {
        panel.root.isVisible = false
        onToggleNsfw(false)
    }

    private fun bindViews(inflated: View): WidgetHomePanelCenterNsfwBinding {
        ViewCompat.setOnApplyWindowInsetsListener(inflated) { view, insets ->
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, insets.systemWindowInsetBottom)
            insets.consumeSystemWindowInsets()
        }
        ViewCompat.requestApplyInsets(inflated)
        return WidgetHomePanelCenterNsfwBinding.bind(inflated).also { binding = it }
    }

    companion object {
        private const val HIDE_DELAY_MILLIS = 500L

        /** Discord's "Age-Restricted Channels and Content" help article. */
        private const val NSFW_HELP_ARTICLE_URL =
            "https://support.discord.com/hc/en-us/articles/115000084051"
    }
}
