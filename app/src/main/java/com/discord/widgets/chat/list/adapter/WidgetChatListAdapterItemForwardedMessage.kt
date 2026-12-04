package com.discord.widgets.chat.list.adapter

import com.discord.widgets.media.toMediaViewerContext
import android.graphics.Color
import android.net.Uri
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.discord.models.message.Message
import com.discord.utilities.view.text.LinkifiedTextView
import com.discord.R
import com.discord.api.botuikit.ComponentType
import com.discord.api.botuikit.SelectItem
import com.discord.api.channel.getDisplayNameOrDefault
import com.discord.api.channel.isPrivate
import com.discord.api.message.MessageFlags
import com.discord.api.message.attachment.MessageAttachment
import com.discord.api.message.attachment.MessageAttachmentType
import com.discord.databinding.WidgetChatListAdapterItemForwardedMessageBinding
import com.discord.models.botuikit.ContainerMessageComponent
import com.discord.plugins.PluginMessageHost
import com.discord.stores.StoreStream
import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.channel.ChannelSelector
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.embed.EmbedResourceUtils
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.textprocessing.DiscordParser
import com.discord.utilities.textprocessing.MarkupEligibility
import com.discord.utilities.textprocessing.MessagePreprocessor
import com.discord.utilities.textprocessing.MessageRenderContext
import com.discord.utilities.time.TimeUtils
import com.discord.utilities.uri.UriHandler
import com.discord.views.ThemedColor
import com.discord.views.sticker.StickerView
import com.discord.widgets.chat.list.FragmentLifecycleListener
import com.discord.widgets.chat.list.InlineMediaView
import com.discord.widgets.chat.list.VoiceMessageView
import com.discord.widgets.chat.list.AudioAttachmentPlayerView
import com.discord.widgets.chat.list.entries.ChatListEntry
import com.discord.widgets.chat.list.entries.AttachmentEntry
import com.discord.widgets.chat.list.entries.BotUiComponentEntry
import com.discord.widgets.chat.list.entries.EmbedEntry
import com.discord.widgets.chat.list.entries.ForwardedMessageEntry
import com.discord.widgets.chat.list.entries.ForwardedSourcePrivacy
import com.discord.widgets.chat.list.entries.StickerEntry
import com.discord.widgets.botuikit.views.ComponentActionListener
import com.discord.widgets.media.WidgetMedia
import dev.mantikafasi.manticord.plugins.api.PluginMessageViews
import dev.mantikafasi.manticord.plugins.api.pluginMessageContext

class WidgetChatListAdapterItemForwardedMessage(
    private val parentAdapter: WidgetChatListAdapter,
) : WidgetChatListItem(R.layout.widget_chat_list_adapter_item_forwarded_message, parentAdapter), FragmentLifecycleListener {
    private val binding = WidgetChatListAdapterItemForwardedMessageBinding.bind(itemView)
    private val pluginHost = PluginMessageHost()
    private val pluginViews = object : PluginMessageViews {
        override val root get() = binding.forwardedMessageCard
        override val content get() = binding.forwardedMessageContent
        override val author = null
        override val timestamp = null
    }
    private val mediaViews = ArrayList<InlineMediaView>()
    private val voiceMessageViews = ArrayList<VoiceMessageView>()
    private val audioPlayerViews = ArrayList<AudioAttachmentPlayerView>()
    private val embedHolders = ArrayList<WidgetChatListAdapterItemEmbed>()
    private val sourceGuildIconChangeDetector = MGImages.DistinctChangeDetector()
    private var rowsRenderKey: Any? = null

    override fun onConfigure(position: Int, data: ChatListEntry) {
        super.onConfigure(position, data)
        val entry = data as ForwardedMessageEntry
        pluginHost.restoreDecorations()
        configureCellHighlight(
            entry.parentMessage,
            binding.chatListAdapterItemHighlightedBg,
            binding.chatListAdapterItemGutterBg,
            entry.isPendingReply,
        )
        val content = entry.state == ForwardedMessageEntry.State.CONTENT
        val hasComponentCard = content && entry.rows.filterIsInstance<BotUiComponentEntry>().any { row ->
            row.messageComponents.any { it is ContainerMessageComponent }
        }
        binding.forwardedMessageCard.setCardBackgroundColor(
            if (hasComponentCard) Color.TRANSPARENT
            else ColorCompat.getThemedColor(itemView.context, R.attr.colorBackgroundSecondary),
        )
        val bodyPadding = if (hasComponentCard) 0 else dp(8)
        binding.forwardedMessageBody.setPadding(0, bodyPadding, 0, bodyPadding)
        binding.forwardedMessageLoading.visibility = if (entry.state == ForwardedMessageEntry.State.LOADING) {
            View.VISIBLE
        } else {
            View.GONE
        }
        binding.forwardedMessageRows.visibility = if (content) View.VISIBLE else View.GONE
        binding.forwardedMessageError.apply {
            val textId = when (entry.state) {
                ForwardedMessageEntry.State.DELETED -> R.string.forwarded_message_deleted
                ForwardedMessageEntry.State.UNAVAILABLE -> R.string.forwarded_message_unavailable
                ForwardedMessageEntry.State.DEPTH_LIMIT -> R.string.forwarded_message_nested_unavailable
                else -> null
            }
            visibility = if (textId == null) View.GONE else View.VISIBLE
            textId?.let(::setText)
        }

        bindContent(entry)
        bindRows(entry)
        binding.forwardedMessagePoll.apply {
            val question = entry.message?.poll?.question?.text
            visibility = if (question.isNullOrBlank()) View.GONE else View.VISIBLE
            text = question
            contentDescription = question?.let { context.getString(R.string.forwarded_message_poll_a11y, it) }
        }
        bindSource(entry)
        binding.root.setOnLongClickListener {
            parentAdapter.eventHandler.onMessageLongClicked(entry.parentMessage, binding.forwardedMessageContent.text, false)
            true
        }
        binding.root.contentDescription = when (entry.state) {
            ForwardedMessageEntry.State.LOADING -> itemView.context.getString(R.string.forwarded_message_loading)
            ForwardedMessageEntry.State.CONTENT -> null
            ForwardedMessageEntry.State.DELETED -> itemView.context.getString(R.string.forwarded_message_deleted)
            ForwardedMessageEntry.State.UNAVAILABLE -> itemView.context.getString(R.string.forwarded_message_unavailable)
            ForwardedMessageEntry.State.DEPTH_LIMIT -> itemView.context.getString(R.string.forwarded_message_nested_unavailable)
        }
        binding.root.importantForAccessibility = if (content) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    private fun bindContent(entry: ForwardedMessageEntry) {
        val message = entry.message
        if (entry.state != ForwardedMessageEntry.State.CONTENT || message == null || message.content.isNullOrBlank()) {
            binding.forwardedMessageContent.visibility = View.GONE
            binding.forwardedMessageContent.text = null
            return
        }
        val rendered = DiscordParser.parseChannelMessage(
            itemView.context,
            message.content.orEmpty(),
            renderContext(message),
            MessagePreprocessor(
                myUserId = parentAdapter.data.userId,
                messageState = null,
                embeds = message.embeds,
                shouldJumboify = true,
                maxNodes = null,
            ),
            MarkupEligibility.parserOptionsFor(message),
            false,
        )
        binding.forwardedMessageContent.visibility = if (rendered.isEmpty()) View.GONE else View.VISIBLE
        binding.forwardedMessageContent.setDraweeSpanStringBuilder(rendered)
        // The menu and plugin caches address this copy in the destination channel.
        val parent = entry.parentMessage
        pluginHost.decorate(pluginViews, pluginMessageContext(
            messageId = parent.id,
            channelId = parent.channelId,
            guildId = parent.guildId,
            authorId = parent.author?.id,
            content = message.content.orEmpty(),
            isAuthorBot = parent.author?.bot == true,
        ))
    }

    private fun renderContext(message: Message): MessageRenderContext {
        val names = message.mentions.orEmpty().associate { mention ->
            mention.id to (mention.globalName?.takeIf(String::isNotBlank) ?: mention.username)
        }
        return MessageRenderContext(
            context = itemView.context,
            myId = parentAdapter.data.userId,
            isAnimationEnabled = true,
            userNames = names,
            channelNames = parentAdapter.data.channelNames,
            roles = null,
            linkColorAttrResId = R.attr.colorTextLink,
            onClickUrl = { context, url, mask -> UriHandler.handleOrUntrusted(context, url, mask) },
            onLongPressUrl = parentAdapter.eventHandler::onUrlLongClicked,
            spoilerColorRes = ThemedColor.resolve(itemView.context, R.attr.theme_chat_spoiler_bg),
            spoilerRevealedColorRes = ThemedColor.resolve(itemView.context, R.attr.theme_chat_spoiler_bg_visible),
            spoilerOnClick = null,
            userMentionOnClick = { userId ->
                parentAdapter.eventHandler.onUserMentionClicked(
                    userId,
                    parentAdapter.data.channelId,
                    parentAdapter.data.guildId,
                )
            },
            channelMentionOnClick = { channelId ->
                ChannelSelector.getInstance().findAndSet(itemView.context, channelId)
            },
        )
    }

    private fun bindRows(entry: ForwardedMessageEntry) {
        val renderKey = listOf(entry.state, entry.rows.map { row ->
            if (row is BotUiComponentEntry) listOf(row.message.id, row.messageComponents, row.messageState) else row
        })
        if (rowsRenderKey == renderKey) return
        rowsRenderKey = renderKey
        mediaViews.forEach(InlineMediaView::onPause)
        mediaViews.clear()
        voiceMessageViews.forEach(VoiceMessageView::releasePlayer)
        voiceMessageViews.clear()
        audioPlayerViews.forEach(AudioAttachmentPlayerView::releasePlayer)
        audioPlayerViews.clear()
        embedHolders.forEach(WidgetChatListAdapterItemEmbed::onPause)
        binding.forwardedMessageRows.removeAllViews()
        if (entry.state != ForwardedMessageEntry.State.CONTENT) return

        var embedIndex = 0
        entry.rows.forEach { row ->
            when (row) {
                is AttachmentEntry -> bindAttachment(row)
                is EmbedEntry -> bindEmbed(row, embedIndex++)
                is StickerEntry -> bindSticker(row)
                is BotUiComponentEntry -> bindComponents(row)
                else -> Unit
            }
        }
    }

    private fun bindAttachment(entry: AttachmentEntry) {
        val attachment = entry.attachment
        if (entry.message.isVoiceMessage()) {
            binding.forwardedMessageRows.addView(VoiceMessageView(itemView.context).also {
                it.layoutParams = matchWidthParams()
                it.configure(attachment)
                voiceMessageViews += it
            })
            return
        }
        val width = attachment.width ?: 0
        val height = attachment.height ?: 0
        if (attachment.type != MessageAttachmentType.FILE && width > 0 && height > 0) {
            val (scaledWidth, scaledHeight) = EmbedResourceUtils.calculateScaledSize(
                actualWidth = width,
                actualHeight = height,
                maxWidth = EmbedResourceUtils.computeMaximumImageWidthPx(itemView.context),
                maxHeight = EmbedResourceUtils.MAX_IMAGE_VIEW_HEIGHT_PX,
                resources = itemView.resources,
            )
            addMedia(scaledWidth, scaledHeight) { media ->
                media.contentDescription = attachment.filename
                media.updateUIWithAttachment(attachment, scaledWidth, scaledHeight, entry.autoPlayGifs)
                media.setOnClickListener {
                    WidgetMedia.launch(itemView.context, attachment, media.currentPositionMs, entry.message.toMediaViewerContext())
                }
            }
            return
        }

        binding.forwardedMessageRows.addView(accessoryText().apply {
            val size = Formatter.formatFileSize(context, attachment.size)
            text = "${attachment.filename}\n$size"
            contentDescription = "${attachment.filename}, $size"
            setCompoundDrawablesWithIntrinsicBounds(
                EmbedResourceUtils.getFileDrawable(attachment.filename),
                0,
                R.drawable.ic_file_download_grey_24dp,
                0,
            )
            // The glyph sits flush against the name otherwise.
            compoundDrawablePadding = dp(FILE_ICON_SPACING_DP)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setOnClickListener {
                val started = parentAdapter.eventHandler.onQuickDownloadClicked(
                    Uri.parse(attachment.url),
                    attachment.filename,
                )
                if (started) {
                    isEnabled = false
                    alpha = 0.3f
                } else {
                    UriHandler.handleOrUntrusted(context, attachment.url)
                }
            }
        })
        if (attachment.isAudio) {
            binding.forwardedMessageRows.addView(AudioAttachmentPlayerView(itemView.context).also {
                it.layoutParams = matchWidthParams()
                it.configure(attachment.url, attachment.durationSecs)
                audioPlayerViews += it
            })
        }
    }

    /** The full embed card, so a forwarded embed keeps its colour bar, author, thumbnail and footer. */
    private fun bindEmbed(entry: EmbedEntry, index: Int) {
        val holder = embedHolders.getOrNull(index)
            ?: WidgetChatListAdapterItemEmbed(parentAdapter).also { embedHolders += it }
        holder.bind(0, entry)
        val view = holder.itemView
        // The forward card owns the press, highlight and long-press, as a message row does for its own.
        view.background = null
        view.setOnClickListener(null)
        view.isClickable = false
        view.isLongClickable = false
        view.findViewById<View>(R.id.chat_list_adapter_item_highlighted_bg).visibility = View.GONE
        view.findViewById<View>(R.id.chat_list_adapter_item_gutter_bg).visibility = View.GONE
        (view.findViewById<View>(R.id.chat_list_item_embed_container_card).layoutParams as ViewGroup.MarginLayoutParams).apply {
            marginStart = dp(ACCESSORY_INSET_DP)
            marginEnd = dp(ACCESSORY_INSET_DP)
        }
        binding.forwardedMessageRows.addView(view)
    }

    private fun bindSticker(entry: StickerEntry) {
        binding.forwardedMessageRows.addView(StickerView(itemView.context).apply {
            val size = dp(STICKER_SIZE_DP)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginStart = dp(ACCESSORY_INSET_DP) }
            clearBackgrounds()
            setSticker(entry.sticker)
            setOnClickListener { parentAdapter.eventHandler.onStickerClicked(entry.message, entry.sticker) }
        })
    }

    private fun bindComponents(entry: BotUiComponentEntry) {
        val listener = ForwardedComponentListener(entry)
        entry.messageComponents.forEach { component ->
            val root = binding.forwardedMessageRows
            parentAdapter.botUiComponentProvider
                .getConfiguredComponentView(listener, component, root, root.childCount)
                ?.let { configured ->
                    val view = configured as View
                    if (component !is ContainerMessageComponent) {
                        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
                            marginStart = dp(COMPONENT_INSET_DP)
                            marginEnd = dp(COMPONENT_INSET_DP)
                        }
                    }
                    root.addView(view)
                }
        }
    }

    private class ForwardedComponentListener(
        override val componentEntry: BotUiComponentEntry,
    ) : ComponentActionListener {
        override fun onButtonComponentClick(componentIndex: Int, customId: String) = Unit

        override fun onSelectComponentClick(
            componentIndex: Int,
            componentType: ComponentType,
            customId: String,
            placeholder: String?,
            options: List<SelectItem>,
            selectedItems: List<SelectItem>,
            minOptionsToSelect: Int,
            maxOptionsToSelect: Int,
            emojiAnimationsEnabled: Boolean,
            defaultValues: List<String>,
        ) = Unit
    }

    private fun addMedia(width: Int, height: Int, bind: (InlineMediaView) -> Unit) {
        binding.forwardedMessageRows.addView(createMedia(width, height).also(bind))
    }

    private fun createMedia(width: Int, height: Int) = InlineMediaView(itemView.context).apply {
        layoutParams = LinearLayout.LayoutParams(width, height).apply {
            marginStart = dp(ACCESSORY_INSET_DP)
            topMargin = dp(ACCESSORY_SPACING_DP)
        }
        setCardBackgroundColor(Color.TRANSPARENT)
        cardElevation = 0f
        mediaViews += this
    }

    private fun accessoryText() = LinkifiedTextView(itemView.context).apply {
        layoutParams = matchWidthParams()
        setPadding(dp(ACCESSORY_INSET_DP), dp(ACCESSORY_SPACING_DP), dp(ACCESSORY_INSET_DP), 0)
        setTextAppearance(R.style.UiKit_TextView)
        setTextColor(ColorCompat.getThemedColor(context, R.attr.colorTextNormal))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.START
    }

    private fun matchWidthParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    private fun dp(value: Int) = (value * itemView.resources.displayMetrics.density).toInt()

    private fun bindSource(entry: ForwardedMessageEntry) {
        val channelId = entry.sourceChannelId
        val messageId = entry.sourceMessageId
        val channel = channelId?.let(StoreStream.getChannels()::getChannel)
        val permissions = channelId?.let { StoreStream.getPermissions().getPermissionsByChannel()[it] }
        val accessible = channel != null && (channel.isPrivate() || PermissionUtils.hasAccess(channel, permissions))
        val timestamp = entry.message?.timestamp?.dateTimeMillis
            ?: messageId?.let(SnowflakeUtils::toTimestamp)
            ?: 0L
        val time = TimeUtils.toReadableTimeString(itemView.context, timestamp)
        val guild = entry.sourceGuildId?.let(StoreStream.getGuilds()::getGuild)
        val sourceVisibility = ForwardedSourcePrivacy.visibility(
            destinationGuildId = parentAdapter.data.guildId.takeUnless { it == 0L },
            sourceGuildId = entry.sourceGuildId,
            channelKnown = channel != null,
            channelAccessible = accessible,
            guildKnown = guild != null,
        )
        val source = ForwardedSourcePrivacy.label(
            sourceVisibility,
            channel?.getDisplayNameOrDefault(itemView.context),
            guild?.name,
        )
        val navigable = ForwardedSourcePrivacy.isNavigable(
            visibility = sourceVisibility,
            channelKnown = channel != null,
            messageKnown = channelId != null && messageId != null && messageId > 0L,
            sourceDeleted = entry.parentMessage.hasFlag(MessageFlags.SOURCE_MESSAGE_DELETED),
        )
        val navigate = if (navigable) {
            View.OnClickListener { StoreStream.getMessagesLoader().jumpToMessage(channelId!!, messageId!!) }
        } else {
            null
        }
        binding.root.isClickable = navigable
        binding.root.isFocusable = false
        binding.root.setOnClickListener(navigate)
        binding.forwardedMessageSourceRow.apply {
            visibility = if (source == null) View.GONE else View.VISIBLE
            isClickable = navigable
            isFocusable = navigable
            setOnClickListener(navigate)
        }
        binding.forwardedMessageSourceGuildIcon.apply {
            visibility = if (guild == null) View.GONE else View.VISIBLE
            if (guild == null) setImageURI(null as String?) else IconUtils.setIcon(this, guild, R.dimen.avatar_size_small, changeDetector = sourceGuildIconChangeDetector)
        }
        binding.forwardedMessageSource.apply {
            text = source?.let { itemView.context.getString(R.string.forwarded_message_source, it, time) }
            contentDescription = text
        }
    }

    override fun onPause() {
        mediaViews.forEach(InlineMediaView::onPause)
        voiceMessageViews.forEach(VoiceMessageView::releasePlayer)
        audioPlayerViews.forEach(AudioAttachmentPlayerView::releasePlayer)
        embedHolders.forEach(WidgetChatListAdapterItemEmbed::onPause)
    }

    override fun onResume() {
        mediaViews.forEach(InlineMediaView::onResume)
        embedHolders.forEach(WidgetChatListAdapterItemEmbed::onResume)
    }

    private companion object {
        const val ACCESSORY_INSET_DP = 12
        const val COMPONENT_INSET_DP = 12
        const val ACCESSORY_SPACING_DP = 8
        const val FILE_ICON_SPACING_DP = 12
        const val STICKER_SIZE_DP = 160
    }
}
