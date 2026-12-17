package com.discord.widgets.botuikit.views

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.discord.R
import com.discord.api.botuikit.ButtonStyle
import com.discord.utilities.uri.UriHandler
import com.discord.api.botuikit.ComponentType
import com.discord.models.botuikit.ActionInteractionComponentState
import com.discord.models.botuikit.ButtonMessageComponent
import com.discord.utilities.dimen.dpToPixels
import com.discord.utilities.view.extensions.setEnabledAlpha
import com.discord.views.typing.TypingDots
import com.discord.widgets.botuikit.ComponentProvider
import com.discord.views.VitoImageView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView

class ButtonComponentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : ConstraintLayout(context, attrs, defStyle), ComponentView<ButtonMessageComponent> {
    override fun configure(
        component: ButtonMessageComponent,
        componentProvider: ComponentProvider,
        componentActionListener: ComponentActionListener,
    ) {
        val button = requireNotNull(findViewById<MaterialButton>(R.id.button))
        val emoji = requireNotNull(findViewById<VitoImageView>(R.id.emoji))
        val label = requireNotNull(findViewById<MaterialTextView>(R.id.label))
        val linkIcon = requireNotNull(findViewById<AppCompatImageView>(R.id.link_icon))
        val loadingDots = requireNotNull(findViewById<TypingDots>(R.id.loading_dots))
        val loading = component.stateInteraction is ActionInteractionComponentState.Loading
        val enabled = component.stateInteraction !is ActionInteractionComponentState.Disabled

        minimumWidth = dpToPixels(if (component.style == ButtonStyle.LINK) 160 else 52)
        configureStyle(button, component.style)
        if (component.emoji != null && loading) emoji.visibility = View.INVISIBLE
        else ComponentViewUtils.run {
            emoji.setEmojiOrHide(component.emoji, component.emojiAnimationsEnabled)
        }
        linkIcon.visibility = if (component.style == ButtonStyle.LINK) View.VISIBLE else View.GONE
        val text = component.label
            ?: context.getString(R.string.interaction_premium_button_unavailable)
                .takeIf { component.style == ButtonStyle.PREMIUM }
        val (start, end) = buttonLabelPaddingDp(text != null, component.hasEmoji(), component.hasIcon())
        label.setPadding(dpToPixels(start), 0, dpToPixels(end), 0)
        label.text = text
        label.visibility = if (loading) View.INVISIBLE else View.VISIBLE
        label.setEnabledAlpha(enabled, 0.65f)
        emoji.setEnabledAlpha(enabled, 0.65f)
        linkIcon.setEnabledAlpha(enabled, 0.65f)
        button.isEnabled = enabled
        button.setOnClickListener {
            val url = component.url
            if (url != null) openWebUrl(url)
            else component.customId?.let { componentActionListener.onButtonComponentClick(component.index, it) }
        }
        loadingDots.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) loadingDots.start() else loadingDots.stop()
        button.isClickable = !loading
    }

    /** Filled styles carry a faint white edge; secondary is a translucent tint with its own edge. */
    fun configureStyle(button: MaterialButton, style: ButtonStyle) {
        val (fill, stroke) = when (style) {
            ButtonStyle.PRIMARY -> R.color.bot_ui_button_primary to R.color.bot_ui_button_filled_border
            ButtonStyle.SUCCESS -> R.color.bot_ui_button_success to R.color.bot_ui_button_filled_border
            ButtonStyle.DANGER -> R.color.bot_ui_button_danger to R.color.bot_ui_button_filled_border
            ButtonStyle.UNKNOWN, ButtonStyle.SECONDARY, ButtonStyle.LINK, ButtonStyle.PREMIUM ->
                R.color.bot_ui_button_secondary to R.color.bot_ui_button_secondary_border
        }
        ViewCompat.setBackgroundTintList(button, ColorStateList.valueOf(ContextCompat.getColor(context, fill)))
        button.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(context, stroke))
        button.strokeWidth = dpToPixels(1)
    }

    override fun type() = ComponentType.BUTTON

    /** The URL is the application's, so it goes through the same untrusted-link path as any embed. */
    private fun openWebUrl(url: String) = UriHandler.handleOrUntrusted(context, url)


    companion object {
        fun inflateComponent(context: Context, root: ViewGroup): ButtonComponentView =
            LayoutInflater.from(context).inflate(
                R.layout.widget_chat_list_bot_ui_button_component,
                root,
                false,
            ) as ButtonComponentView
    }
}

internal fun buttonLabelPaddingDp(hasLabel: Boolean, hasEmoji: Boolean, hasIcon: Boolean): Pair<Int, Int> =
    if (!hasLabel) 0 to if (hasEmoji && hasIcon) 8 else 12
    else (if (hasEmoji) 8 else 12) to (if (hasIcon) 8 else 12)
