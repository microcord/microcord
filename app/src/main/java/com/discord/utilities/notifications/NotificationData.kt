package com.discord.utilities.notifications

import android.content.Context
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.message.Message
import com.discord.api.guildscheduledevent.GuildScheduledEventEntityType
import com.discord.api.message.activity.MessageActivityType
import com.discord.api.sticker.Sticker
import com.discord.models.deserialization.gson.registerDiscordApiTypeAdapters
import com.discord.utilities.SnowflakeUtils
import com.discord.i18n.FormatUtils
import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import java.security.MessageDigest

enum class NotificationKind { MESSAGE, DIRECT_MESSAGE, SOCIAL, GENERAL }

enum class NotificationSource { LOCAL, GATEWAY }

/** Server-side notification kind, sent as `notif_type_id`. */
enum class NotifType(val id: Int) {
    MESSAGE_CREATE(1),
    RELATIONSHIP_ADD(3),
    FRIEND_SUGGESTION_CREATE(4),
    GUILD_STREAM_START(6),
    STAGE_INSTANCE_CREATE(7),
    GUILD_SCHEDULED_EVENT_UPDATE(8),
    FORUM_THREAD_CREATED(9),
    TOP_MESSAGES_PUSH(10),
    MISSED_MESSAGE_PUSH(11),
    FRIEND_REQUEST_REMINDER_PUSH(13),
    HOME_LIFECYCLE_PUSH(14),
    POLL_ENDED_PUSH(15),
    NUDGE_NEW_FRIEND_DM_PUSH(16),
    REACTIONS_PUSH_NOTIFICATION(23),
    SUSPICIOUS_SESSION(27),
    NEW_USER_SESSION(28);

    companion object {
        fun fromId(id: Int?): NotifType? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The notification channel a push belongs in, so Android can offer one switch per kind of
 * notification rather than one for everything.
 *
 * Derived from [NotifType] and not from the payload's own `notification_channel`, which is
 * deprecated and which the current client no longer reads.
 */
enum class PushChannel(val id: String, val label: String) {
    CALLS("Calls", "Incoming calls"),
    DIRECT_MESSAGES("DirectMessages", "Direct messages"),
    MESSAGES("Messages", "Messages"),
    SOCIAL("Social", "Social"),
    FRIEND_REQUESTS("FriendRequests", "Friend requests"),
    REACTIONS("Reactions", "Reactions"),
    POLLS("Polls", "Polls"),
    FORUM_THREAD_CREATED("Forum Post Create", "Forum notifications"),
    GUILD_EVENT_LIVE("Guild Event Live", "Event notifications"),
    GUILD_HIGHLIGHTS("GuildHighlights", "Server highlights"),
    STAGE_LIVE("Stage Live", "Stage notifications"),
    SYSTEM_MESSAGES("SystemMessages", "Discord system messages"),
    OTHER("General", "Other server notifications");

    companion object {
        fun forPush(pushType: PushType?, notifTypeId: Int?, channelType: Int): PushChannel? {
            if (pushType == PushType.CALL_RING || pushType == PushType.CALL_RING_END) return CALLS
            return when (NotifType.fromId(notifTypeId)) {
                NotifType.MESSAGE_CREATE ->
                    if (channelType == Channel.DM || channelType == Channel.GROUP_DM) DIRECT_MESSAGES else MESSAGES
                NotifType.RELATIONSHIP_ADD -> FRIEND_REQUESTS
                NotifType.FRIEND_SUGGESTION_CREATE,
                NotifType.GUILD_STREAM_START,
                NotifType.FRIEND_REQUEST_REMINDER_PUSH,
                NotifType.NUDGE_NEW_FRIEND_DM_PUSH,
                -> SOCIAL
                NotifType.STAGE_INSTANCE_CREATE -> STAGE_LIVE
                NotifType.GUILD_SCHEDULED_EVENT_UPDATE -> GUILD_EVENT_LIVE
                NotifType.FORUM_THREAD_CREATED -> FORUM_THREAD_CREATED
                NotifType.POLL_ENDED_PUSH -> POLLS
                NotifType.REACTIONS_PUSH_NOTIFICATION -> REACTIONS
                NotifType.TOP_MESSAGES_PUSH,
                NotifType.MISSED_MESSAGE_PUSH,
                NotifType.HOME_LIFECYCLE_PUSH,
                -> OTHER
                NotifType.SUSPICIOUS_SESSION, NotifType.NEW_USER_SESSION -> SYSTEM_MESSAGES
                null -> null
            }
        }
    }
}

enum class PushNotificationType(val wireValue: String) {
    REMINDER("reminder");

    companion object {
        fun fromWireValue(value: String?): PushNotificationType? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class PushType(val wireValue: String) {
    ACTIVITY_START("ACTIVITY_START"),
    APPLICATION_LIBRARY_INSTALL_COMPLETE("APPLICATION_LIBRARY_INSTALL_COMPLETE"),
    CALL_ACK("CALL_ACK"),
    CALL_CONNECT("CALL_CONNECT"),
    CALL_RING("CALL_RING"),
    CALL_RING_END("CALL_RING_END"),
    CHANNEL_ACK("CHANNEL_ACK"),
    FORUM_THREAD_CREATED("FORUM_THREAD_CREATED"),
    FRIEND_SUGGESTION_CREATE("FRIEND_SUGGESTION_CREATE"),
    GENERIC_PUSH_NOTIFICATION_SENT("GENERIC_PUSH_NOTIFICATION_SENT"),
    GUILD_SCHEDULED_EVENT_UPDATE("GUILD_SCHEDULED_EVENT_UPDATE"),
    GUILD_STREAM_START("GUILD_STREAM_START"),
    MESSAGE_CREATE("MESSAGE_CREATE"),
    RELATIONSHIP_ADD("RELATIONSHIP_ADD"),
    STAGE_INSTANCE_CREATE("STAGE_INSTANCE_CREATE");

    /** Carries no notification of its own; it retracts ones already showing. */
    val isDismissal: Boolean
        get() = this == CALL_ACK || this == CALL_RING_END || this == CHANNEL_ACK

    companion object {
        fun fromWireValue(value: String): PushType? = entries.firstOrNull { it.wireValue == value }
    }
}

data class NotificationData(
    val kind: NotificationKind,
    val channelId: Long,
    val messageId: Long? = null,
    val guildId: Long? = null,
    val title: String,
    val body: String,
    val sender: String = title,
    val conversationTitle: String? = title,
    val isGroupConversation: Boolean = kind == NotificationKind.MESSAGE,
    val senderKey: String = sender,
    val senderImportant: Boolean = false,
    val iconUrl: String? = null,
    val avatarIconUrl: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val authGeneration: Int,
    val allowReply: Boolean = false,
    val source: NotificationSource = NotificationSource.LOCAL,
    /** Push payload discriminator (`MESSAGE_CREATE`, `top_messages_push`, …); null for local notifications. */
    val type: String? = null,
    /** Where the server says a tap should land, for types a channel id cannot express. */
    val deepLink: String? = null,
    /** Android channel id, resolved from the payload's `notif_type_id`; see [PushChannel]. */
    val notificationChannelId: String? = null,
    /**
     * Which signed-in account this was sent to.
     *
     * Only present once the device is registered for more than one account, since the server has no
     * reason to disambiguate before that.
     */
    val receivingUserId: Long? = null,
) {
    /**
     * An id for a notification with no channel to key off. Falling back to the channel id would
     * give every one of them the same id, so each would replace the last.
     */
    fun standaloneNotificationId(): Int =
        ((type.orEmpty() + deepLink.orEmpty() + title).hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

    /** The complete 126.21 data-message payload. Values remain private user content and must not be logged. */
    data class PushPayload(
        val type: String,
        val messageId: Long,
        val messageActivityType: MessageActivityType?,
        val messageApplicationName: String?,
        val messageType: Int,
        val messageContent: String?,
        val parentChannel: Channel?,
        val channel: Channel,
        val acknowledgementChannelIds: List<Long>,
        val userId: Long,
        val userUsername: String?,
        val userDiscriminator: Int?,
        val userAvatar: String?,
        val guildMemberAvatar: String?,
        val relationshipType: Int,
        val deepLink: String?,
        val guildId: Long,
        val guildName: String?,
        val guildIcon: String?,
        val activityType: Int,
        val activityName: String?,
        val applicationId: Long,
        val applicationName: String?,
        val applicationIcon: String?,
        val sticker: Sticker?,
        val attachmentFilename: String?,
        val customTitle: String?,
        val subtitle: String?,
        val titleResourceName: String?,
        val subtitleResourceName: String?,
        val stageInstanceTopic: String?,
        val guildScheduledEventEntityType: GuildScheduledEventEntityType?,
        val guildScheduledEventId: Long?,
        val notificationType: PushNotificationType?,
        val trackingType: String?,
        val notifTypeId: Int?,
        /** Watermark for the channels in [acknowledgementChannelIds]; see [PushType.isDismissal]. */
        val sentAtMs: Long?,
        val expandSubtitle: Boolean,
        val notificationId: String?,
        /** The account the push was addressed to, once the device serves more than one. */
        val receivingUserId: Long?,
    ) {
        val pushType: PushType? get() = PushType.fromWireValue(type)

        val normalizedGuildId: Long get() = guildId

        /** The channels a dismissal retracts. Older payloads name only the one they were sent for. */
        val ackChannelIds: List<Long>
            get() = acknowledgementChannelIds.ifEmpty { listOfNotNull(channel.id.takeIf { it > 0L }) }

        /**
         * Notifications for a message newer than this survive the ack, which is how a message that
         * lands between the read happening elsewhere and the ack arriving here keeps its
         * notification. Zero when the server sent no watermark, which clears unconditionally.
         */
        val ackMessageId: Long get() = sentAtMs?.let(SnowflakeUtils::fromTimestamp) ?: 0L

        val isGroupConversation: Boolean = pushType == PushType.MESSAGE_CREATE && channel.type in setOf(
            Channel.GUILD_TEXT,
            Channel.GUILD_VOICE,
            Channel.GROUP_DM,
            Channel.ANNOUNCEMENT_THREAD,
            Channel.PUBLIC_THREAD,
            Channel.PRIVATE_THREAD,
        )

        fun isValid(): Boolean = when (pushType) {
            PushType.ACTIVITY_START -> activityType != ACTIVITY_TYPE_STREAMING
            PushType.GUILD_SCHEDULED_EVENT_UPDATE -> guildScheduledEventEntityType in setOf(
                GuildScheduledEventEntityType.STAGE_INSTANCE,
                GuildScheduledEventEntityType.VOICE,
                GuildScheduledEventEntityType.EXTERNAL,
            )
            // A dismissal is always acted on; it has no content of its own to validate.
            PushType.CALL_ACK,
            PushType.CALL_CONNECT,
            PushType.CALL_RING_END,
            PushType.CHANNEL_ACK,
            PushType.APPLICATION_LIBRARY_INSTALL_COMPLETE,
            PushType.CALL_RING,
            PushType.FORUM_THREAD_CREATED,
            PushType.FRIEND_SUGGESTION_CREATE,
            PushType.GENERIC_PUSH_NOTIFICATION_SENT,
            PushType.GUILD_STREAM_START,
            PushType.MESSAGE_CREATE,
            PushType.RELATIONSHIP_ADD,
            PushType.STAGE_INSTANCE_CREATE,
            -> true
            // An unrecognised type is still worth showing: the server only pushes what the
            // account opted into, and new notification kinds ship faster than this enum.
            null -> !customTitle.isNullOrBlank() || !messageContent.isNullOrBlank()
        }

        override fun toString(): String = "PushPayload(type=$type, fields=<redacted>)"

        companion object {
            fun parse(data: Map<String, String>): PushPayload {
                val message = parseMessage(data["message"])
                val rawGuildId = data.longOrUnset("guild_id")
                val parentChannel = channel(
                    type = UNSET_INT,
                    guildId = rawGuildId,
                    name = data["parent_name"],
                    id = data.longOrUnset("parent_id"),
                    rtcRegion = data["rtc_region"],
                )
                val channel = channel(
                    type = data.intOrUnset("channel_type"),
                    guildId = rawGuildId,
                    name = data["channel_name"],
                    id = data.longOrUnset("channel_id"),
                    icon = data["channel_icon"],
                    rtcRegion = data["rtc_region"],
                )
                return PushPayload(
                    type = data["type"].orEmpty(),
                    messageId = data.longOrUnset("message_id"),
                    messageActivityType = data["message_activity_type"]?.toIntOrNull()?.let { MessageActivityType.fromApiInt(it) },
                    messageApplicationName = data["message_application_name"],
                    messageType = data.intOrUnset("message_type_"),
                    messageContent = data["message_content"],
                    parentChannel = parentChannel,
                    channel = channel,
                    acknowledgementChannelIds = parseAcknowledgementChannelIds(data["channel_ids"]),
                    userId = data.longOrUnset("user_id"),
                    userUsername = data["user_username"],
                    userDiscriminator = data["user_discriminator"]?.toIntOrNull(),
                    userAvatar = data["user_avatar"],
                    guildMemberAvatar = data["user_guild_avatar"],
                    relationshipType = data.intOrUnset("rel_type"),
                    deepLink = data["deeplink"],
                    guildId = when {
                        rawGuildId != UNSET_LONG -> rawGuildId
                        channel.type == Channel.DM || channel.type == Channel.GROUP_DM -> 0L
                        else -> UNSET_LONG
                    },
                    guildName = data["guild_name"],
                    guildIcon = data["guild_icon"],
                    activityType = data.intOrUnset("activity_type"),
                    activityName = data["activity_name"],
                    applicationId = data.longOrUnset("application_id"),
                    applicationName = data["application_name"],
                    applicationIcon = data["application_icon"],
                    sticker = message?.stickers?.firstOrNull(),
                    attachmentFilename = message?.attachments?.firstOrNull()?.filename,
                    customTitle = data["title"],
                    subtitle = data["subtitle"],
                    titleResourceName = data["title_resource_name"],
                    subtitleResourceName = data["subtitle_resource_name"],
                    stageInstanceTopic = data["stage_instance_topic"],
                    guildScheduledEventEntityType = data["guild_scheduled_event_entity_type"]
                        ?.toIntOrNull()
                        ?.let(::guildScheduledEventEntityType),
                    guildScheduledEventId = data["guild_scheduled_event_id"]?.toLongOrNull(),
                    notificationType = PushNotificationType.fromWireValue(data["notification_type"]),
                    trackingType = data["tracking_type"],
                    notifTypeId = data["notif_type_id"]?.toIntOrNull(),
                    sentAtMs = data["sent_at_ms"]?.toLongOrNull(),
                    expandSubtitle = data["expand_subtitle"]?.toBoolean() ?: false,
                    notificationId = data["notification_id"],
                    receivingUserId = data["receiving_user_id"]?.toLongOrNull(),
                )
            }

            fun parseAcknowledgementChannelIds(value: String?): List<Long> = value.orEmpty()
                .split(',')
                .mapNotNull { it.toLongOrNull()?.takeUnless { id -> id == UNSET_LONG } }

            private fun Map<String, String>.intOrUnset(key: String) = this[key]?.toIntOrNull() ?: UNSET_INT

            private fun Map<String, String>.longOrUnset(key: String) = this[key]?.toLongOrNull() ?: UNSET_LONG

            private fun guildScheduledEventEntityType(value: Int) =
                GuildScheduledEventEntityType.entries.firstOrNull { it.apiValue == value }
                    ?: GuildScheduledEventEntityType.UNKNOWN

            private fun parseMessage(value: String?): Message? = value?.let { json ->
                runCatching {
                    GsonBuilder()
                        .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                        .registerDiscordApiTypeAdapters()
                        .create()
                        .fromJson(json, Message::class.java)
                }.getOrNull()
            }

            private fun channel(
                type: Int,
                guildId: Long,
                name: String?,
                id: Long,
                icon: String? = null,
                rtcRegion: String?,
            ) = Channel(
                topic = null,
                type = type,
                guildId = guildId,
                name = name,
                lastMessageId = 0L,
                id = id,
                ownerId = 0L,
                recipientIds = null,
                recipients = null,
                position = 0,
                permissionOverwrites = null,
                userLimit = 0,
                bitrate = 0,
                icon = icon,
                originChannelId = 0L,
                applicationId = 0L,
                nicks = null,
                nsfw = false,
                parentId = 0L,
                memberListId = null,
                rateLimitPerUser = 0,
                defaultAutoArchiveDuration = null,
                rtcRegion = rtcRegion,
                flags = null,
                guildHashes = null,
                availableTags = null,
                appliedTags = null,
                threadMetadata = null,
                messageCount = null,
                memberCount = null,
                memberIdsPreview = null,
                member = null,
            )
        }
    }

    companion object {
        const val UNSET_INT = -1
        const val UNSET_LONG = -1L
        private const val ACTIVITY_TYPE_STREAMING = 1

        fun parsePushPayload(data: Map<String, String>): PushPayload = PushPayload.parse(data)

        private val MARKUP = Regex("""<@!?(\d+)>|<@&(\d+)>|<#(\d+)>|<a?:(\w+):\d+>|<t:(-?\d{1,17})(?::[tTdDfFsSR])?>""")

        /**
         * Message markup as people read it, since a system notification shows raw text: mentions
         * become `@name`, custom emoji `:name:` and timestamps a date, as RN's `unparseWithMeta`
         * does for notifications. A name nobody can resolve reads like Discord's placeholders.
         */
        fun plainText(
            content: String,
            user: (Long) -> String? = { null },
            channel: (Long) -> String? = { null },
            role: (Long) -> String? = { null },
        ): String = MARKUP.replace(content) { match ->
            val (userId, roleId, channelId, emoji, timestamp) = match.destructured
            when {
                userId.isNotEmpty() -> "@" + (user(userId.toLong()) ?: "unknown-user")
                roleId.isNotEmpty() -> "@" + (role(roleId.toLong()) ?: "deleted-role")
                channelId.isNotEmpty() -> "#" + (channel(channelId.toLong()) ?: "deleted-channel")
                emoji.isNotEmpty() -> ":$emoji:"
                else -> java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                    .format(java.util.Date(timestamp.toLong() * 1000))
            }
        }

        fun messageBody(
            context: Context,
            content: String?,
            stickerName: String?,
            attachmentFilename: String?,
        ): String = stickerName?.let {
                FormatUtils.format(context.getString(R.string.sticker_notification_body), "stickerName" to it)
            }
            ?: content?.takeIf(String::isNotBlank)
            ?: attachmentFilename?.let {
                FormatUtils.format(context.getString(R.string.notification_body_attachment), "filename" to it)
            }
            ?: ""
    }
}

class NotificationCache(private val maxMessages: Int = 20) {
    data class Snapshot(val notificationId: Int, val messages: List<NotificationData>)

    private val channels = mutableMapOf<Long, MutableList<NotificationData>>()

    /**
     * Channels exempt from exactly one ack-driven clear.
     *
     * A direct reply acks the channel it replied to. Without this exemption that ack would also
     * cancel a notification that arrived between the reply being typed and the ack landing.
     */
    private val ignoreNextClearForAck = mutableSetOf<Long>()

    /** Channels whose cached messages have been posted to the tray at least once. */
    private val posted = mutableSetOf<Long>()

    init { require(maxMessages > 0) }

    /**
     * [isShowing] is whether the tray still shows this channel's notification. When this cache
     * posted one and it is gone, it was swiped away, opened, or cleared by the other process (the
     * push process and the main process each keep their own cache), so its messages are not
     * carried into the next notification. Entries still waiting for their first post are kept.
     */
    @Synchronized
    fun add(data: NotificationData, isShowing: Boolean = true): Snapshot {
        if (data.channelId <= 0L) return Snapshot(data.standaloneNotificationId(), listOf(data))
        if (!isShowing && posted.remove(data.channelId)) channels.remove(data.channelId)
        val messages = channels.getOrPut(data.channelId) { mutableListOf() }
        data.messageId?.let { id -> messages.removeAll { it.messageId == id } }
        messages += data
        if (messages.size > maxMessages) messages.subList(0, messages.size - maxMessages).clear()
        return Snapshot(notificationId(data.channelId), messages.toList())
    }

    /**
     * Drops the cached notifications for [channelId] and returns the notification id to cancel, or
     * null when nothing should be cancelled — including when an ack-driven clear was consumed by
     * the exemption set by [setIgnoreNextClearForAck].
     */
    @Synchronized
    fun removeChannel(channelId: Long, isAckRequest: Boolean = false): Int? {
        if (isAckRequest && ignoreNextClearForAck.remove(channelId)) return null
        ignoreNextClearForAck.remove(channelId)
        posted.remove(channelId)
        return channels.remove(channelId)?.let { notificationId(channelId) }
    }

    @Synchronized
    fun markPosted(channelId: Long) {
        if (channels.containsKey(channelId)) posted += channelId
    }

    /**
     * Whether a clear for [channelId] should go ahead, consuming the ack exemption if one is set.
     *
     * Separate from [removeChannel] because a clear must still reach the system tray when the cache
     * is empty — a broadcast receiver woken into a fresh process has no cached notifications, and
     * the tray notification is still there.
     */
    @Synchronized
    fun consumeAckExemption(channelId: Long, isAckRequest: Boolean): Boolean {
        if (isAckRequest && ignoreNextClearForAck.remove(channelId)) return false
        ignoreNextClearForAck.remove(channelId)
        return true
    }

    @Synchronized
    fun setIgnoreNextClearForAck(channelId: Long, shouldIgnore: Boolean) {
        if (shouldIgnore) ignoreNextClearForAck += channelId else ignoreNextClearForAck -= channelId
    }

    @Synchronized
    fun get(channelId: Long): Snapshot? =
        channels[channelId]?.let { Snapshot(notificationId(channelId), it.toList()) }

    companion object {
        fun notificationId(channelId: Long): Int =
            ((channelId xor (channelId ushr 32)).toInt() and Int.MAX_VALUE).coerceAtLeast(1)
    }
}

internal sealed class NotificationCommand(val authSession: String?) {
    class MarkRead(val channelId: Long, val messageId: Long, session: String) : NotificationCommand(session)
    class Reply(val channelId: Long, val text: String, session: String) : NotificationCommand(session)
    class Delete(val channelId: Long) : NotificationCommand(null)
    class Cancel(val notificationId: Int) : NotificationCommand(null)
}

internal object NotificationActionSession {
    fun fromToken(token: String?): String? = token?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    fun matches(session: String?, token: String?): Boolean = session != null && session == fromToken(token)
}

internal object NotificationActionValidator {
    fun validate(
        action: String?,
        channelId: Long,
        messageId: Long,
        notificationId: Int,
        authSession: String?,
        reply: CharSequence? = null,
    ): NotificationCommand? {
        return when (action) {
            NotificationActionReceiver.ACTION_MARK_READ ->
                authSession?.takeIf { it.isNotBlank() && channelId > 0 && messageId > 0 }
                    ?.let { NotificationCommand.MarkRead(channelId, messageId, it) }
            NotificationActionReceiver.ACTION_REPLY -> reply?.toString()?.takeIf { it.isNotBlank() && it.length <= 2_000 }
                ?.let { text -> authSession?.takeIf { it.isNotBlank() && channelId > 0 }
                    ?.let { NotificationCommand.Reply(channelId, text, it) } }
            NotificationActionReceiver.ACTION_DELETE ->
                if (channelId > 0) NotificationCommand.Delete(channelId) else null
            NotificationActionReceiver.ACTION_CANCEL ->
                if (notificationId > 0) NotificationCommand.Cancel(notificationId) else null
            else -> null
        }
    }
}
