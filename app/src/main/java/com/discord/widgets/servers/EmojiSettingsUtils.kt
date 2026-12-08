package com.discord.widgets.servers

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import com.discord.R
import com.discord.models.guild.Guild
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.premium.PremiumUtils

/**
 * Manticord: rules React Native's expression settings share (`EmojiConstants`, `EmojiUtils`,
 * `GuildSettingsModalEmoji`).
 */
object EmojiSettingsUtils {
    /** RN `EMOJI_MAX_LENGTH`. */
    const val MAX_NAME_LENGTH = 32
    private const val MIN_NAME_LENGTH = 2

    /** RN `EMOJI_MAX_FILESIZE_KB`. */
    const val MAX_FILESIZE_KB = 256

    /** RN `EMOJI_RE`: anything outside `[A-Za-z0-9_]`, spelled out so no Unicode flag widens it. */
    private val DISALLOWED_NAME_CHARS = Regex("[^A-Za-z0-9_]")

    /** RN `sanitizeEmojiName`: strip, cut to 32, then pad with `_` to the 2-character minimum. */
    fun sanitizeName(name: String): String =
        DISALLOWED_NAME_CHARS.replace(name, "").take(MAX_NAME_LENGTH).padEnd(MIN_NAME_LENGTH, '_')

    /**
     * Slots in one pool. Static and animated emoji have separate pools of the same size, so each
     * section counts only its own kind (RN `computeSectionItem`).
     */
    fun availableSlots(maxSlots: Int, used: Int): Int = (maxSlots - used).coerceAtLeast(0)

    /**
     * RN `getMaxEmojiSlots` reads `premium_features.additional_emoji_slots`, which this project's
     * guild model does not carry yet; the boost tier grants the same slots, so it stands in.
     */
    fun maxSlots(guild: Guild): Int = PremiumUtils.getGuildEmojiMaxCount(guild)

    /**
     * One row of a React Native `TableRowGroup` drawn by a list: the card's corners round only at
     * its first ([start]) and last ([end]) row, with the row's ripple clipped to that shape.
     */
    fun cardRowBackground(context: Context, start: Boolean, end: Boolean): Drawable {
        val radius = CARD_RADIUS_DP * context.resources.displayMetrics.density
        val top = if (start) radius else 0f
        val bottom = if (end) radius else 0f
        val radii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
        val shape = GradientDrawable().apply {
            cornerRadii = radii
            setColor(ColorCompat.getThemedColor(context, R.attr.colorBackgroundModifierSelected))
        }
        val mask = GradientDrawable().apply {
            cornerRadii = radii
            setColor(0xFFFFFFFF.toInt())
        }
        val ripple = ColorStateList.valueOf(ColorCompat.getThemedColor(context, R.attr.colorBackgroundModifierActive))
        return RippleDrawable(ripple, shape, mask)
    }

    /** Matches [com.discord.widgets.chat.list.actions.MessageMenuGroup]'s corners. */
    private const val CARD_RADIUS_DP = 16
}
