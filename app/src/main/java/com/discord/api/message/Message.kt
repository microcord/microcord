package com.discord.api.message

import com.discord.api.application.Application
import com.discord.api.botuikit.Component
import com.discord.api.channel.Channel
import com.discord.api.guildmember.GuildMember
import com.discord.api.interaction.Interaction
import com.discord.api.interaction.MessageInteractionMetadata
import com.discord.api.message.activity.MessageActivity
import com.discord.api.message.activity.MessageActivityInstance
import com.discord.api.message.attachment.MessageAttachment
import com.discord.api.message.call.MessageCall
import com.discord.api.message.embed.MessageEmbed
import com.discord.api.message.reaction.MessageReaction
import com.discord.api.message.reaction.MessageReactionEmoji
import com.discord.api.message.role_subscription.RoleSubscriptionData
import com.discord.api.soundboard.SoundboardSound
import com.discord.api.sticker.Sticker
import com.discord.api.sticker.StickerPartial
import com.discord.api.user.User
import com.discord.api.utcdatetime.UtcDateTime
import com.discord.utilities.persister.CachedFormat
import com.google.gson.annotations.SerializedName

@CachedFormat
data class Message(
    val id: Long,
    val channelId: Long,
    val author: User? = null,
    val content: String? = null,
    val timestamp: UtcDateTime? = null,
    val editedTimestamp: UtcDateTime? = null,
    val tts: Boolean? = null,
    val mentionEveryone: Boolean? = null,
    val mentions: List<User>? = null,
    val mentionRoles: List<Long>? = null,
    val attachments: List<MessageAttachment>? = null,
    val embeds: List<MessageEmbed>? = null,
    val reactions: List<MessageReaction>? = null,
    val nonce: String? = null,
    val pinned: Boolean? = null,
    val webhookId: Long? = null,
    val type: Int? = null,
    val activity: MessageActivity? = null,
    val application: Application? = null,
    val applicationId: Long? = null,
    val messageReference: MessageReference? = null,
    val flags: Long? = null,
    val stickers: List<Sticker>? = null,
    val stickerItems: List<StickerPartial>? = null,
    val referencedMessage: Message? = null,
    val interaction: Interaction? = null,
    val thread: Channel? = null,
    val components: List<Component>? = null,
    val call: MessageCall? = null,
    val guildId: Long? = null,
    val member: GuildMember? = null,
    val hit: Boolean? = null,
    val roleSubscriptionData: RoleSubscriptionData? = null,
    val messageSnapshots: List<MessageSnapshot>? = null,
    val poll: MessagePoll? = null,
    val resolved: MessageResolvedData? = null,
    val activityInstance: MessageActivityInstance? = null,
    val interactionMetadata: MessageInteractionMetadata? = null,
    val lobbyId: Long? = null,
    val mentionChannels: List<Channel>? = null,
    val purchaseNotification: MessagePurchaseNotification? = null,
    val giftInfo: MessageGiftInfo? = null,
    val changelogId: Long? = null,
    val soundboardSounds: List<SoundboardSound>? = null,
    val potions: List<Potion>? = null,
    val sharedClientTheme: SharedClientTheme? = null,
    @SerializedName("guild_space_data", alternate = ["guildSpaceData"])
    val guildSpaceData: GuildSpaceData? = null,
    @SerializedName("gifting_prompt", alternate = ["giftingPrompt"])
    val giftingPrompt: GiftingPrompt? = null,
    @SerializedName("chat_wallpaper_info", alternate = ["chatWallpaperInfo"])
    val chatWallpaperInfo: ChatWallpaperInfo? = null,
) {
    override fun toString() =
        "Message(id=$id, channelId=$channelId, guildId=$guildId, content=<redacted>, nonce=<redacted>)"
}

@CachedFormat
data class MessageReference(
    val guildId: Long?,
    val channelId: Long?,
    val messageId: Long?,
    val type: Int? = null,
    val failIfNotExists: Boolean? = null,
    val forwardOnly: ForwardOnly? = null,
)

@CachedFormat
data class ForwardOnly(
    val attachmentIds: List<Long>? = null,
    val embedIndices: List<Int>? = null,
)

@CachedFormat
data class MessageSnapshot(val message: Message)

data class MessageResolvedData(
    val users: Map<Long, User>? = null,
    val members: Map<Long, ResolvedGuildMember>? = null,
)

data class ResolvedGuildMember(
    val roles: List<Long> = emptyList(),
    val nick: String? = null,
    val premiumSince: String? = null,
    val joinedAt: UtcDateTime? = null,
    val pending: Boolean = false,
    val avatar: String? = null,
    val communicationDisabledUntil: UtcDateTime? = null,
)

data class MessagePoll(
    val question: PollMedia,
    val answers: List<PollAnswer>,
    val expiry: UtcDateTime?,
    val duration: Int? = null,
    val allowMultiselect: Boolean,
    val layoutType: Int,
    val results: PollResults? = null,
)

data class PollAnswer(
    val answerId: Int,
    val pollMedia: PollMedia,
)

data class PollMedia(
    val text: String? = null,
    val emoji: PollEmoji? = null,
)

data class PollEmoji(
    val id: Long? = null,
    val name: String? = null,
    val animated: Boolean? = null,
)

data class PollResults(
    @com.google.gson.annotations.SerializedName("is_finalized") val finalized: Boolean,
    val answerCounts: List<PollAnswerCount>,
)

data class PollAnswerCount(
    val id: Int,
    val count: Int,
    val meVoted: Boolean,
)

data class PollVoteEvent(
    val userId: Long,
    val channelId: Long,
    val messageId: Long,
    val guildId: Long? = null,
    val answerId: Int,
)

data class PollVoters(val users: List<User>)

data class MessagePurchaseNotification(
    val type: Int? = null,
    val guildProductPurchase: GuildProductPurchase? = null,
)

data class GuildProductPurchase(
    val listingId: Long? = null,
    val productName: String? = null,
)

data class MessageGiftInfo(
    val emoji: MessageReactionEmoji? = null,
    val sound: MessageSoundboardSound? = null,
)

data class MessageSoundboardSound(val id: String? = null)

data class ChatWallpaperInfo(val name: String?)

data class GiftingPrompt(
    @SerializedName("gift_intent_type", alternate = ["giftIntentType"]) val giftIntentType: Int?,
    @SerializedName("recipient_user_id", alternate = ["recipientUserId"]) val recipientUserId: Long?,
)

data class Potion(
    val usedBy: Long? = null,
    val type: Int? = null,
    val emoji: List<MessageReactionEmoji>? = null,
    val createdAt: UtcDateTime? = null,
)

data class SharedClientTheme(
    val colors: List<String>? = null,
    val gradientAngle: Int? = null,
    val baseMix: Int? = null,
    val baseTheme: Int? = null,
)
