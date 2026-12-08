package com.discord.utilities.fcm

import android.app.ActivityManager
import android.content.Context
import com.discord.api.channel.Channel
import com.discord.app.AppLog
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.notifications.NotificationData
import com.discord.utilities.notifications.NotificationKind
import com.discord.utilities.notifications.NotificationSource
import com.discord.utilities.notifications.PushChannel
import com.discord.utilities.notifications.PushType
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives pushes from Firebase and hands them to [NotificationClient].
 *
 * The transport is the only thing here: parsing, gating and rendering already exist, so this
 * translates the flat string map Firebase delivers into the payload model and gets out of the way.
 */
class FCMMessagingService : FirebaseMessagingService() {

    /**
     * A new registration id. [NotificationClient] republishes it to `StoreNotifications`, which is
     * what posts it to `/users/@me/devices`.
     */
    override fun onNewToken(token: String) {
        NotificationClient.onNewToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val mainImportance = (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .runningAppProcesses.orEmpty()
            .firstOrNull { it.processName == packageName }
            ?.importance
        AppLog.d(
            "FCM message received. type=${message.data["type"]} fields=${message.data.size} " +
                "notification=${message.notification != null} mainImportance=$mainImportance",
        )
        // The main process saves the snapshot; this process may have read it hours ago.
        NotificationClient.reloadPersistedSettings()
        // An ack with no watermark of its own falls back to Firebase's own send time.
        val data = message.data.toMutableMap()
        if (!data.containsKey("sent_at_ms") && message.sentTime > 0L) data["sent_at_ms"] = message.sentTime.toString()
        val payload = runCatching { NotificationData.parsePushPayload(data) }
            .onFailure { AppLog.e("Unparseable push payload: ${it.javaClass.simpleName}") }
            .getOrNull() ?: return
        if (!payload.isValid()) {
            AppLog.w("Dropping invalid FCM payload. type=${payload.type}")
            return
        }
        // A dismissal retracts what is already showing rather than adding to it: the account read
        // the channel, or answered the call, somewhere else. This runs even while the main app is
        // alive — skipping it here is what left this process's cache with messages that were
        // already read, so a later push re-rendered them into the tray.
        if (payload.pushType?.isDismissal == true) {
            payload.ackChannelIds.forEach {
                NotificationClient.clear(it, applicationContext, isAckRequest = true, ackMessageId = payload.ackMessageId)
            }
            AppLog.d("FCM dismissal type=${payload.type} channels=${payload.ackChannelIds.size}")
            return
        }
        if (isMainProcessForeground(mainImportance)) {
            // The visible app shows this as an in-app banner from its Gateway socket, as the
            // reference does with a foreground push.
            AppLog.d("Dropping FCM render because the main process is foreground")
            return
        }
        val delivery = NotificationClient.handlePushNotification(payload.toNotificationData(), applicationContext)
        AppLog.d("FCM delivery result=$delivery type=${payload.type}")
    }

    private fun NotificationData.PushPayload.toNotificationData(): NotificationData {
        val isDirect = normalizedGuildId == 0L
        val messageNotification = pushType == PushType.MESSAGE_CREATE
        val resolvedTitle = if (messageNotification) messageTitle() else customTitle ?: channel.name ?: guildName.orEmpty()
        val username = userUsername.orEmpty()
        return NotificationData(
            kind = when (pushType) {
                PushType.MESSAGE_CREATE, PushType.FORUM_THREAD_CREATED ->
                    if (isDirect) NotificationKind.DIRECT_MESSAGE else NotificationKind.MESSAGE
                PushType.RELATIONSHIP_ADD, PushType.FRIEND_SUGGESTION_CREATE -> NotificationKind.SOCIAL
                else -> NotificationKind.GENERAL
            },
            channelId = channel.id,
            messageId = messageId.takeIf { it != NotificationData.UNSET_LONG },
            guildId = normalizedGuildId.takeIf { it != 0L && it != NotificationData.UNSET_LONG },
            title = resolvedTitle,
            body = NotificationData.messageBody(
                this@FCMMessagingService,
                // This process has no stores, so only the markup itself can be cleaned up.
                messageContent?.let(NotificationData::plainText),
                sticker?.name,
                attachmentFilename,
            ),
            sender = subtitle?.takeIf(String::isNotBlank)?.let { "$username $it" } ?: username.ifBlank { resolvedTitle },
            conversationTitle = resolvedTitle.takeUnless { channel.type == Channel.DM },
            isGroupConversation = isGroupConversation,
            senderKey = "$userId:${subtitle.orEmpty()}",
            senderImportant = relationshipType == 1,
            iconUrl = mainIconUrl(),
            avatarIconUrl = IconUtils.getForGuildMember(
                guildMemberAvatar,
                guildId,
                userId,
                size = 128,
                allowAnimation = false,
            ) ?: IconUtils.getForUser(userId, userAvatar, userDiscriminator, size = 128),
            timestamp = messageId.takeIf { it > 0L }?.let(SnowflakeUtils::toTimestamp) ?: System.currentTimeMillis(),
            // A push is only raised while the client is not holding the socket, so it lands in the
            // tray exactly as a gateway-sourced one does.
            source = NotificationSource.GATEWAY,
            // Push arrives with no session to compare against; the renderer only rejects negatives.
            authGeneration = 0,
            allowReply = pushType == PushType.MESSAGE_CREATE &&
                channel.type != Channel.GUILD_VOICE &&
                NotificationClient.getSettings().canReplyTo(channel.id),
            type = type,
            deepLink = deepLink,
            notificationChannelId = PushChannel.forPush(pushType, notifTypeId, channel.type)?.id,
            receivingUserId = receivingUserId,
        )
    }
}

/**
 * Whether the main process will surface a message itself, so a push must not.
 *
 * Only a foreground app can be relied on. A backgrounded one is cached, and Android's cached-app
 * freezer suspends it (and its Gateway socket) seconds later while it still counts as running, so
 * "the main process exists" left every message unnotified until the app was reopened. Both
 * processes may render the same message while a backgrounded app is still thawed; the renderer
 * dedupes them through the tray.
 */
internal fun isMainProcessForeground(importance: Int?): Boolean =
    importance != null && importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

internal fun NotificationData.PushPayload.messageTitle(): String = when (channel.type) {
    Channel.DM -> userUsername.orEmpty()
    Channel.GROUP_DM -> channel.name ?: userUsername.orEmpty()
    Channel.GUILD_TEXT,
    Channel.GUILD_VOICE,
    Channel.GUILD_ANNOUNCEMENT,
    Channel.ANNOUNCEMENT_THREAD,
    Channel.PUBLIC_THREAD,
    Channel.PRIVATE_THREAD,
    -> listOfNotNull(guildName?.takeIf(String::isNotBlank), channel.name?.takeIf(String::isNotBlank))
        .joinToString(" #")
    else -> customTitle ?: channel.name ?: guildName.orEmpty()
}

internal fun NotificationData.PushPayload.mainIconUrl(): String? = when (channel.type) {
    Channel.DM -> IconUtils.getForUser(userId, userAvatar, userDiscriminator, size = 128)
    Channel.GROUP_DM -> IconUtils.getForChannel(channel.id, channel.icon, channel.type, false, 128)
    Channel.GUILD_TEXT,
    Channel.GUILD_VOICE,
    Channel.GUILD_ANNOUNCEMENT,
    Channel.ANNOUNCEMENT_THREAD,
    Channel.PUBLIC_THREAD,
    Channel.PRIVATE_THREAD,
    -> IconUtils.getForGuild(guildId, guildIcon, allowAnimation = false, size = 128)
    else -> IconUtils.getForChannel(channel.id, channel.icon, channel.type, false, 128)
}
