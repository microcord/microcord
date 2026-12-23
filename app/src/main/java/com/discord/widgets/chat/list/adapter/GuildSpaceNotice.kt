package com.discord.widgets.chat.list.adapter

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import androidx.annotation.StringRes
import com.discord.R
import com.discord.api.message.GuildSpaceData
import com.discord.api.message.GuildSpaceData.Leaderboard
import com.discord.api.message.GuildSpaceData.Music
import com.discord.models.member.GuildMember
import com.discord.stores.StoreStream
import com.discord.utilities.spans.ClickableSpan
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.views.ThemedColor
import com.discord.widgets.chat.list.entries.MessageEntry

internal fun GuildSpaceData?.noticeIcon(): Int = when {
    this?.whiteboardBusy != null -> R.drawable.ic_guild_space_brush
    this?.leaderboard != null -> R.drawable.ic_guild_space_trophy
    else -> R.drawable.ic_guild_space_music
}

@StringRes
internal fun Leaderboard.template(): Int? {
    if (userId == null || value == null || stat == null || stat !in Leaderboard.HOURS_PLAYED..Leaderboard.UNIQUE_GAMES_PLAYED) {
        return null
    }
    return when (event) {
        Leaderboard.COMPETITION_ENDED -> R.string.guild_space_winner
        Leaderboard.LEADER_CHANGED -> R.string.guild_space_lead_changed
        Leaderboard.COMPETITION_STARTED -> when (stat) {
            Leaderboard.HOURS_PLAYED -> R.string.guild_space_start_time
            Leaderboard.DAYS_PLAYED -> R.string.guild_space_start_days
            else -> R.string.guild_space_start_games
        }
        else -> null
    }
}

// The secondary stat is milliseconds even when the competition counts games or days.
// Time-only competitions can omit it. Hours deliberately continue past 24.
internal fun Leaderboard.gameTime(): String {
    val minutes = (secondaryValue?.takeIf { it > 0 } ?: value ?: 0L).coerceAtLeast(0) / 60_000
    return if (minutes < 60) "${minutes}m" else "${minutes / 60}h ${minutes % 60}m"
}

private fun Leaderboard.score(context: Context): String {
    val count = value ?: return ""
    val plural = when (stat) {
        Leaderboard.DAYS_PLAYED -> R.plurals.guild_space_days
        Leaderboard.UNIQUE_GAMES_PLAYED -> R.plurals.guild_space_games
        else -> return context.getString(R.string.guild_space_time, gameTime())
    }
    return context.resources.getQuantityString(plural, count.toInt(), count, gameTime())
}

/** A quoted notice uses the same text without interactive spans or the Guild Space action. */
internal fun MessageEntry.guildSpaceText(context: Context, guildId: Long, onUser: ((Long) -> Unit)? = null): CharSequence? {
    val data = message.guildSpaceData ?: return null
    fun name(id: Long?): CharSequence? {
        id ?: return null
        val member = StoreStream.getGuilds().getMember(guildId, id)
        val label = nickOrUsernames[id] ?: StoreStream.getUsers().getUsers()[id]?.getDisplayName(member?.identityNick())
            ?: member?.identityNick() ?: return null
        if (onUser == null) return label
        val color = GuildMember.getColor(member, ThemedColor.resolve(context, R.attr.colorHeaderPrimary))
        return SpannableString(label).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ClickableSpan(color, false) { onUser(id) }, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    data.whiteboardBusy?.let { board ->
        val users = board.sampledUserIds.orEmpty().asSequence().mapNotNull(::name).take(2).toList()
        val others = (board.connectedUserCount ?: 0) - users.size
        if (users.isEmpty() || others <= 0) return context.getString(R.string.guild_space_whiteboard)
        val template = if (users.size == 1) R.string.guild_space_whiteboard_one else R.string.guild_space_whiteboard_two
        return TextUtils.expandTemplate(
            context.getString(template), users.first(), users.getOrNull(1) ?: "",
            context.resources.getQuantityString(R.plurals.guild_space_whiteboard_others, others, others),
        )
    }
    data.leaderboard?.let { board ->
        val template = board.template() ?: return null
        val unknown = context.getString(R.string.unknown_user)
        return TextUtils.expandTemplate(
            context.getString(template), name(board.userId) ?: unknown,
            name(board.secondaryUserId) ?: unknown, board.score(context),
        )
    }
    val music = data.music ?: return null
    return when (music.event) {
        Music.TOP_SONG_CHANGED -> music.trackTitle?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.guild_space_top_song, it) }
            ?: context.getString(R.string.guild_space_song_unknown)
        Music.TOP_ARTIST_CHANGED -> music.artistName?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.guild_space_top_artist, it) }
            ?: context.getString(R.string.guild_space_artist_unknown)
        Music.TOP_LISTENER_CHANGED -> name(music.userId)
            ?.let { TextUtils.expandTemplate(context.getString(R.string.guild_space_top_listener), it) }
            ?: context.getString(R.string.guild_space_listener_unknown)
        else -> null
    }
}
