package com.discord.widgets.servers.settings.invites

import android.os.CountDownTimer
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.channel.getDisplayNameOrDefault
import com.discord.databinding.InviteSettingsCardBinding
import com.discord.i18n.i18nFormat
import com.discord.models.domain.ModelInvite
import com.discord.models.member.GuildMember
import com.discord.models.user.CoreUser
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.mg_recycler.MGRecyclerViewHolder
import java.util.Locale

/**
 * Manticord: one invite as React Native's InstantInvite card draws it. The actions button opens
 * [com.discord.widgets.servers.WidgetServerSettingsInstantInvitesActions] (Share, Copy, Revoke), as
 * does tapping the card.
 */
class InviteSettingsCard(
    adapter: WidgetServerSettingsInstantInvites.Adapter,
) : MGRecyclerViewHolder<
    WidgetServerSettingsInstantInvites.Adapter,
    WidgetServerSettingsInstantInvites.Model.InviteItem,
>(R.layout.invite_settings_card, adapter) {

    private val binding = InviteSettingsCardBinding.bind(itemView)
    private var countdownTimer: CountDownTimer? = null
    private var timedCode: String? = null

    override fun onConfigure(position: Int, data: WidgetServerSettingsInstantInvites.Model.InviteItem) {
        super.onConfigure(position, data)
        val invite = data.invite
        val context = itemView.context
        binding.inviteCardCode.text = invite.code
        binding.inviteCard.setOnClickListener { adapter.onInviteSelected(invite) }
        binding.inviteCardActions.setOnClickListener { adapter.onInviteSelected(invite) }
        val channelName = invite.channel?.getDisplayNameOrDefault(context, includePrefix = false)
        binding.inviteCardChannel.text = channelName
        binding.inviteCardChannel.isVisible = channelName != null
        binding.inviteCardChannelIcon.isVisible = channelName != null
        val inviter = invite.getInviter()
        binding.inviteCardInviter.isVisible = inviter != null
        if (inviter != null) {
            val user = CoreUser(inviter)
            binding.inviteCardInviterName.text = GuildMember.getNickOrUsername(data.guildMember, user)
            IconUtils.setIcon(binding.inviteCardInviterAvatar, user, R.dimen.avatar_size_standard, guildMember = data.guildMember)
        }
        // RN `InstantInviteUsesLabel`: "Uses: 3/10", or just the count without a cap.
        val uses = if (invite.getMaxUses() != 0) "${invite.getUses()}/${invite.getMaxUses()}" else "${invite.getUses()}"
        binding.inviteCardUses.text = context.i18nFormat(R.string.invite_settings_uses, "uses" to uses)
        configureExpiry(invite)
    }

    /** RN shows the countdown only for an invite that expires at all. */
    private fun configureExpiry(invite: ModelInvite) {
        val expires = invite.getMaxAge() != 0
        binding.inviteCardExpiry.isVisible = expires
        if (!expires) {
            cancelTimer()
            return
        }
        val remaining = invite.getTimeToExpirationMillis()
        if (remaining <= 0L) {
            cancelTimer()
            showRemaining(0L)
            return
        }
        if (invite.code == timedCode) return
        cancelTimer()
        showRemaining(remaining)
        timedCode = invite.code
        countdownTimer = object : CountDownTimer(remaining, 1_000L) {
            override fun onTick(millisUntilFinished: Long) = showRemaining(millisUntilFinished)

            override fun onFinish() {
                showRemaining(0L)
                adapter.onInviteExpired(invite)
            }
        }.also { it.start() }
    }

    private fun showRemaining(millis: Long) {
        val seconds = millis / 1_000L
        val days = seconds / 86_400L
        val clock = String.format(Locale.getDefault(), "%02d:%02d:%02d", seconds / 3_600L % 24, seconds / 60L % 60, seconds % 60)
        binding.inviteCardExpiryTime.text = if (days > 0) String.format(Locale.getDefault(), "%d:%s", days, clock) else clock
    }

    private fun cancelTimer() {
        countdownTimer?.cancel()
        countdownTimer = null
        timedCode = null
    }
}
