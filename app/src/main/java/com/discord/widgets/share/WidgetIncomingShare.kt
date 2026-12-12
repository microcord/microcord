package com.discord.widgets.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.friendNicknameResolver
import com.discord.api.channel.getDisplayName
import com.discord.api.permission.Permission
import com.discord.api.premium.PremiumTier
import com.discord.app.AppActivity
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.app.appViewModels
import com.discord.databinding.ViewImageBinding
import com.discord.databinding.WidgetIncomingShareBinding
import com.discord.databinding.WidgetIncomingShareDestinationItemBinding
import com.discord.databinding.WidgetIncomingShareModernBinding
import com.discord.dialogs.ImageUploadFailedDialog
import com.discord.utilities.attachments.AttachmentLimits
import com.discord.models.guild.Guild
import com.discord.models.domain.emoji.Emoji
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.models.message.Message
import com.discord.models.user.MeUser
import com.discord.stores.StoreSlowMode
import com.discord.stores.StoreStream
import com.discord.utilities.ShareUtils
import com.discord.utilities.analytics.AnalyticsTracker
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.textprocessing.InputEmojiSpans
import com.discord.utilities.attachments.UploadAttachment
import com.discord.utilities.messagesend.MessageResult
import com.discord.utilities.messagesend.MessageSendCoordinator
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.rx.ui
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.user.UserUtils.getDisplayName
import com.discord.utilities.user.UserUtils.isStaff
import com.discord.widgets.captcha.WidgetCaptchaBottomSheet
import com.discord.widgets.chat.input.WidgetChatInput
import com.discord.widgets.chat.input.emoji.WidgetEmojiPickerSheet
import com.discord.widgets.user.search.WidgetGlobalSearchAdapter
import com.discord.widgets.user.search.WidgetGlobalSearchModel
import com.discord.widgets.user.search.WidgetGlobalSearchViewModel
import com.discord.views.VitoImageView
import rx.Subscription

class WidgetIncomingShare : AppFragment() {
    private var binding: WidgetIncomingShareBinding? = null

    /** The modern screen is the default; the legacy one stays behind a feature flag. Both share view ids. */
    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }

    /** The modern composer's send button; the legacy screen sends from the toolbar menu instead. */
    private var sendButton: View? = null
    private val searchViewModel: WidgetGlobalSearchViewModel by appViewModels { WidgetGlobalSearchViewModel() }
    private lateinit var resultsAdapter: WidgetGlobalSearchAdapter
    private val previewAdapter = AttachmentAdapter(::removeAttachment)

    private var content = ShareUtils.SharedContent(null, null, emptyList(), null)
    private var selected: WidgetGlobalSearchModel.ItemDataPayload? = null

    /** The modern screen's ticked destinations, in the order they were ticked. */
    private val selections = LinkedHashMap<String, WidgetGlobalSearchModel.ItemDataPayload>()
    private val destinationAdapter = DestinationAdapter(::toggle)
    private var pendingSends = 0

    /** The first ticked destination, opened once every send is done, as the reference does. */
    private var destination: Channel? = null
    private var latestSearchModel: WidgetGlobalSearchModel? = null
    private var isOnCooldown = false
    private var isSending = false
    private var forwardSource: Message? = null
    private var forwardRequested = false
    private var cooldownSubscription: Subscription? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(if (modern) R.layout.widget_incoming_share_modern else R.layout.widget_incoming_share, container, false)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = WidgetIncomingShareBinding.bind(view).also { this.binding = it }
        val modernBinding = if (modern) WidgetIncomingShareModernBinding.bind(view) else null
        sendButton = modernBinding?.externalShareSend?.apply { setOnClickListener { send() } }
        if (modern) binding.externalShareComment.setEndIconOnClickListener {
            WidgetEmojiPickerSheet.showForText(childFragmentManager) { emoji ->
                val field = this.binding?.externalShareComment?.editText ?: return@showForText
                val start = field.selectionStart.coerceAtLeast(0)
                insertEmoji(start, field.selectionEnd.coerceAtLeast(start), emoji)
            }
        }
        content = ShareUtils.SharedContent(
            arguments?.getString(ARG_TEXT),
            arguments?.getString(ARG_SUBJECT),
            arguments?.getStringArrayList(ARG_URIS).orEmpty().map(Uri::parse),
            arguments?.getLong(ARG_DIRECT_SHARE_ID, 0L)?.takeIf { it > 0 },
        )
        arguments?.getLong(ARG_FORWARD_CHANNEL_ID, 0L)?.takeIf { it > 0L }?.let { channelId ->
            forwardRequested = true
            val messageId = arguments?.getLong(ARG_FORWARD_MESSAGE_ID, 0L) ?: 0L
            forwardSource = StoreStream.getMessages().getMessage(channelId, messageId)
        }

        binding.actionBarToolbar.apply {
            if (forwardRequested) {
                // The modern title is a centered child view; the toolbar's own title stays empty.
                modernBinding?.externalShareTitle?.setText(R.string.forward_message) ?: setTitle(R.string.forward_message)
            }
            setNavigationOnClickListener { closeShare() }
            setNavigationContentDescription(R.string.close)
        }
        binding.externalShareComment.editText?.apply {
            setText(content.message)
            addTextChangedListener(SimpleTextWatcher { updateSendMenu() })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND && receivers().isNotEmpty()) {
                    send()
                    true
                } else {
                    false
                }
            }
        }
        binding.externalShareList.apply {
            adapter = previewAdapter
            ViewCompat.setNestedScrollingEnabled(this, false)
            setHasFixedSize(true)
            val spacing = (8 * resources.displayMetrics.density).toInt()
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    outRect.right = spacing
                    if (parent.getChildAdapterPosition(view) == 0) outRect.left = spacing
                }
            })
        }
        binding.externalShareSearchResults.apply {
            resultsAdapter = MGRecyclerAdapter.configure(WidgetGlobalSearchAdapter(this))
            adapter = if (modern) destinationAdapter else resultsAdapter
            ViewCompat.setNestedScrollingEnabled(this, false)
            setHasFixedSize(false)
        }
        resultsAdapter.onSelectedListener = { _, isLongPress, item ->
            if (!isLongPress && item !is WidgetGlobalSearchModel.ItemHeader) select(item)
        }
        binding.externalShareSearch.editText?.addTextChangedListener(
            SimpleTextWatcher(searchViewModel::setFilter),
        )
        binding.externalShareSearch.editText?.setOnFocusChangeListener { _, focused ->
            if (focused && !modern) binding.scrollView.smoothScrollTo(0, binding.externalShareComment.bottom)
        }
        binding.widgetChannelSearchItemRemove.setOnClickListener {
            select(null)
            binding.externalShareSearch.postDelayed({
                binding.externalShareSearch.editText?.requestFocus()
                binding.externalShareSearch.editText?.let(::showKeyboard)
            }, 200L)
        }
        binding.searchFlipper.apply {
            inAnimation = AnimationUtils.loadAnimation(context, R.anim.abc_grow_fade_in_from_bottom)
            outAnimation = AnimationUtils.loadAnimation(context, R.anim.abc_shrink_fade_out_from_bottom)
        }
        binding.incomingShareResultsFlipper.displayedChild = 1
        content.uris.forEachIndexed { index, uri ->
            AnalyticsTracker.addAttachment(
                AnalyticsTracker.ATTACHMENT_SOURCE_SHARE,
                requireContext().contentResolver.getType(uri).orEmpty(),
                index,
            )
        }
        renderContent()
        select(null)
        if (forwardRequested && forwardSource == null) {
            showError(IllegalStateException("Forward source unavailable"))
        }
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        searchViewModel.observeViewState().ui(this).subscribe(::renderSearch)
        observeCooldown()
    }

    override fun onDestroyView() {
        cooldownSubscription?.unsubscribe()
        cooldownSubscription = null
        binding = null
        sendButton = null
        super.onDestroyView()
    }

    private fun renderContent() {
        val binding = binding ?: return
        previewAdapter.items = content.uris
        binding.externalShareListWrap.visibility = if (content.uris.isEmpty()) View.GONE else View.VISIBLE
        val hint = if (forwardSource != null || modern) {
            getString(R.string.forward_message_optional_comment)
        } else if (content.uris.isEmpty()) {
            getString(R.string.upload_area_leave_a_comment)
        } else {
            getString(R.string.add_a_comment_optional)
        }
        // The modern field disables the floating label, which makes TextInputLayout drop its hint.
        if (modern) binding.externalShareComment.editText?.hint = hint else binding.externalShareComment.hint = hint
        updateSendMenu()
    }

    private fun renderSearch(model: WidgetGlobalSearchModel) {
        val binding = binding ?: return
        latestSearchModel = model
        val directShareId = content.directShareId
        if (modern) {
            val all = shareResults(model.data, null).filterNot { it is WidgetGlobalSearchModel.ItemHeader }
            // Search lists a DM'd user twice, as the DM channel and as the user; keep the DM row.
            val dmChannelIds = all.mapNotNullTo(HashSet()) { (it as? WidgetGlobalSearchModel.ItemChannel)?.channel?.id }
            val rows = all.filterNot { it is WidgetGlobalSearchModel.ItemUser && it.channel?.id in dmChannelIds }
            destinationAdapter.submit(rows, selections.keys)
            binding.incomingShareResultsFlipper.displayedChild = if (rows.isEmpty()) 1 else 0
            if (selections.isEmpty() && directShareId != null) {
                rows.firstOrNull { it.channel?.id == directShareId }?.let(::toggle)
            }
            return
        }
        val rows = shareResults(model.data, selected?.key)
        resultsAdapter.setData(rows)
        binding.incomingShareResultsFlipper.displayedChild = if (rows.any { it !is WidgetGlobalSearchModel.ItemHeader }) 0 else 1
        binding.externalShareSearchResults.scrollToPosition(0)

        if (selected == null && directShareId != null) {
            rows.firstOrNull { it.channel?.id == directShareId }?.let(::select)
        }
    }

    /** Modern multi-select: ticks or unticks [item] in place, keeping the list where it is. */
    private fun toggle(item: WidgetGlobalSearchModel.ItemDataPayload) {
        if (isSending) return
        if (selections.remove(item.key) == null) selections[item.key] = item
        destinationAdapter.setSelected(selections.keys)
        updateSendMenu()
    }

    private fun receivers(): List<WidgetGlobalSearchModel.ItemDataPayload> =
        if (modern) selections.values.toList() else listOfNotNull(selected)

    private fun select(item: WidgetGlobalSearchModel.ItemDataPayload?) {
        if (modern) {
            updateSendMenu()
            return
        }
        selected = item
        val binding = binding ?: return
        binding.searchFlipper.displayedChild = if (item == null) 0 else 1
        binding.externalShareSearch.isFocusable = item == null
        binding.externalShareComment.editText?.imeOptions = if (item == null) {
            android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
        } else {
            android.view.inputmethod.EditorInfo.IME_ACTION_SEND
        }
        when (item) {
            is WidgetGlobalSearchModel.ItemChannel -> binding.widgetChannelSearchItem.onConfigure(item)
            is WidgetGlobalSearchModel.ItemGuild -> binding.widgetChannelSearchItem.onConfigure(item)
            is WidgetGlobalSearchModel.ItemUser -> binding.widgetChannelSearchItem.onConfigure(item)
        }
        latestSearchModel?.let(::renderSearch)
        binding.scrollView.post { binding.scrollView.scrollTo(0, 0) }
        observeCooldown()
        updateSendMenu()
    }

    /** Puts [emoji]'s sendable text over `start..end`; custom emoji are then drawn as their image. */
    private fun insertEmoji(start: Int, end: Int, emoji: Emoji) {
        val field = binding?.externalShareComment?.editText ?: return
        val text = field.text ?: return
        val insert = emoji.getMessageContentReplacement()
        text.replace(start, end, insert)
        field.setSelection(start + insert.length)
        if (emoji is ModelEmojiCustom) InputEmojiSpans.render(field, start, start + insert.length, emoji)
    }

    private fun observeCooldown() {
        cooldownSubscription?.unsubscribe()
        val channelId = selected?.channel?.id
        cooldownSubscription = StoreStream.getSlowMode().observeCooldownSecs(channelId, StoreSlowMode.Type.MessageSend)
            .ui(this)
            .subscribe { seconds -> isOnCooldown = seconds > 0 }
    }

    private fun updateSendMenu() {
        val binding = binding ?: return
        val comment = binding.externalShareComment.editText?.text?.toString().orEmpty()
        val enabled = canSend(receivers().isNotEmpty(), comment, content.uris.size, forwardSource != null) && !isSending
        sendButton?.let { button ->
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else DISABLED_SEND_ALPHA
            return
        }
        binding.actionBarToolbar.menu.clear()
        binding.actionBarToolbar.inflateMenu(if (enabled) R.menu.menu_external_share else R.menu.menu_empty)
        binding.actionBarToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.menu_send) {
                send()
                true
            } else {
                false
            }
        }
    }

    private fun send() {
        val receivers = receivers().takeIf { it.isNotEmpty() } ?: return
        if (isOnCooldown) {
            Toast.makeText(requireContext(), R.string.channel_slowmode_desc_short, Toast.LENGTH_SHORT).show()
            return
        }
        setSending(true)
        pendingSends = receivers.size
        destination = null
        receivers.forEach { receiver ->
            resolveChannel(receiver) { result ->
                binding?.root?.post {
                    if (!isAdded) return@post
                    result.onSuccess { channel ->
                        if (receiver === receivers.first()) destination = channel
                        sendToChannel(channel, receiver)
                    }.onFailure(::showError)
                }
            }
        }
    }

    /** One destination is done; drop it so a retry after a partial failure skips it, and close after the last. */
    private fun onSent(receiver: WidgetGlobalSearchModel.ItemDataPayload) {
        if (selections.remove(receiver.key) != null) destinationAdapter.setSelected(selections.keys)
        pendingSends -= 1
        if (pendingSends > 0) return
        setSending(false)
        if (forwardSource == null) openDestination()
        closeShare()
    }

    /**
     * The reference's `onSendCompleted`: continue in the app on the conversation just shared to.
     * A forward is started from inside a chat, so it just closes back to it instead.
     */
    private fun openDestination() {
        val channel = destination ?: return
        StoreStream.selectChannel(channel.guildId, channel.id)
        startActivity(
            Intent(requireContext(), AppActivity.Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private fun resolveChannel(
        receiver: WidgetGlobalSearchModel.ItemDataPayload,
        completed: (Result<Channel>) -> Unit,
    ) {
        when (receiver) {
            is WidgetGlobalSearchModel.ItemChannel -> completed(Result.success(receiver.channel))
            is WidgetGlobalSearchModel.ItemUser -> receiver.channel?.let { completed(Result.success(it)) }
                ?: StoreStream.createPrivateChannel(listOf(receiver.user.id), completed)
            is WidgetGlobalSearchModel.ItemGuild -> shareChannel(receiver.guild)?.let { completed(Result.success(it)) }
                ?: completed(Result.failure(IllegalStateException("No sendable channel")))
            else -> completed(Result.failure(IllegalArgumentException("Unsupported recipient")))
        }
    }

    private fun sendToChannel(
        channel: Channel,
        receiver: WidgetGlobalSearchModel.ItemDataPayload,
        forwarded: Boolean = false,
    ) {
        val source = forwardSource
        if (source != null && !forwarded) {
            sendForwardToChannel(source, channel, receiver)
            return
        }
        val context = requireContext()
        val attachments = runCatching {
            content.uris.mapIndexed { index, uri ->
                UploadAttachment.from(context.contentResolver, index.toLong(), uri, uri.lastPathSegment ?: "attachment")
            }
        }.getOrElse {
            showError(it)
            return
        }
        val me = StoreStream.getUsers().getMe()
        val guild = StoreStream.getGuilds().getGuild(channel.guildId)
        val violation = AttachmentLimits.validate(attachments.map(UploadAttachment::size), me, guild)
        if (violation != null) {
            setSending(false)
            ImageUploadFailedDialog.show(
                parentFragmentManager,
                isPremium(me.premiumTier),
                violation,
                onResendCompressed = null,
                isVideo = attachments.any { it.mimeType.startsWith("video/") },
            )
            return
        }

        val coordinator = WidgetChatInput.coordinatorProvider() ?: run {
            showError(IllegalStateException("Message sender unavailable"))
            return
        }
        val submission = coordinator.send(
            MessageSendCoordinator.Send(
                channelId = channel.id,
                guildId = channel.guildId.takeUnless { it == 0L },
                content = binding?.externalShareComment?.editText?.text?.toString().orEmpty(),
                canSend = true,
                systemDm = channel.type == Channel.DM && channel.recipients.orEmpty().any { it.system == true },
                attachments = attachments.takeIf { it.isNotEmpty() },
            ),
        )
        when (submission) {
            is MessageSendCoordinator.Submission.Accepted -> {
                coordinator.observeUpdates().ui(this).subscribe { update ->
                    if (update.requestId != submission.requestId) return@subscribe
                    when (update) {
                        is MessageSendCoordinator.Update.Reconciled -> onSent(receiver)
                        is MessageSendCoordinator.Update.Failed -> {
                            if (update.result is MessageResult.CaptchaRequired) {
                                showCaptcha(coordinator, submission.requestId, update.result)
                            } else {
                                showSendFailure(update.result)
                            }
                        }
                        is MessageSendCoordinator.Update.Cancelled -> setSending(false)
                        is MessageSendCoordinator.Update.Optimistic -> Unit
                    }
                }
            }
            is MessageSendCoordinator.Submission.Rejected -> showSendFailure(submission.result)
        }
    }

    private fun sendForwardToChannel(
        source: Message,
        destination: Channel,
        receiver: WidgetGlobalSearchModel.ItemDataPayload,
    ) {
        val sourceChannel = StoreStream.getChannels().getChannel(source.channelId)
        val permissions = StoreStream.getPermissions().getPermissionsByChannel()
        if (!ForwardingPolicy.canForward(source, sourceChannel, permissions[source.channelId])) {
            showError(IllegalStateException("Forward source unavailable"))
            return
        }
        val issue = ForwardingPolicy.destinationIssue(
            source,
            sourceChannel!!,
            destination,
            permissions[destination.id],
        )
        if (issue != null) {
            showError(IllegalStateException("Forward destination unavailable"))
            return
        }
        ForwardMessageSender.send(destination.id, source, sourceChannel).restSubscribeOn().ui(this).subscribe({
            val comment = binding?.externalShareComment?.editText?.text?.toString().orEmpty()
            if (comment.isBlank()) onSent(receiver) else sendToChannel(destination, receiver, forwarded = true)
        }, ::showError)
    }

    private fun closeShare() {
        if (parentFragmentManager.backStackEntryCount > 0) {
            parentFragmentManager.popBackStack()
        } else {
            requireActivity().finish()
        }
    }

    private fun setSending(sending: Boolean) {
        isSending = sending
        binding?.dimmerView?.setDimmed(sending)
        updateSendMenu()
    }

    private fun showCaptcha(
        coordinator: MessageSendCoordinator,
        requestId: String,
        result: MessageResult.CaptchaRequired,
    ) {
        setSending(false)
        val challenge = result.challenge ?: return
        WidgetCaptchaBottomSheet.show(parentFragmentManager, requestId, challenge) { solution ->
            if (solution == null) return@show
            setSending(true)
            if (!coordinator.retry(requestId, solution)) showError(IllegalStateException("Message retry unavailable"))
        }
    }

    private fun showSendFailure(result: MessageResult) {
        setSending(false)
        val message = when (result) {
            is MessageResult.Slowmode -> R.string.channel_slowmode_desc_short
            MessageResult.NoValidContent -> R.string.message_too_long_header
            else -> R.string.error
        }
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }

    private fun showError(@Suppress("UNUSED_PARAMETER") error: Throwable) {
        setSending(false)
        Toast.makeText(requireContext(), R.string.error, Toast.LENGTH_SHORT).show()
    }

    private fun removeAttachment(uri: Uri) {
        content = content.copy(uris = content.uris.filterNot { it == uri })
        renderContent()
    }

    private fun shareChannel(guild: Guild): Channel? {
        val permissions = StoreStream.getPermissions().getPermissionsByChannel()
        return StoreStream.getChannels().getChannelsForGuild(guild.id).values
            .filter(::isSendableChannel)
            .filter { canUseDestination(it, permissions[it.id]) }
            .sortedBy { it.position }
            .firstOrNull()
    }

    private fun shareResults(
        rows: List<WidgetGlobalSearchModel.ItemDataPayload>,
        selectedKey: String?,
    ): List<WidgetGlobalSearchModel.ItemDataPayload> {
        val permissions = StoreStream.getPermissions().getPermissionsByChannel()
        val meId = StoreStream.getUsers().getMe().id
        val filtered = rows.filter { item ->
            item.key != selectedKey && when (item) {
                is WidgetGlobalSearchModel.ItemHeader -> true
                is WidgetGlobalSearchModel.ItemChannel -> isSendableChannel(item.channel) &&
                    item.channel.recipients.orEmpty().none { it.system == true } &&
                    canUseDestination(item.channel, permissions[item.channel.id])
                is WidgetGlobalSearchModel.ItemUser -> !item.user.isSystemUser && item.user.id != meId
                is WidgetGlobalSearchModel.ItemGuild -> shareChannel(item.guild) != null
                else -> false
            }
        }
        return filtered.filterIndexed { index, item ->
            val next = filtered.drop(index + 1).firstOrNull()
            item !is WidgetGlobalSearchModel.ItemHeader || next != null && next !is WidgetGlobalSearchModel.ItemHeader
        }
    }

    private fun canUseDestination(channel: Channel, permissions: Long?): Boolean {
        val source = forwardSource
        if (source == null) return !forwardRequested && canSendInChannel(channel, permissions)
        val sourceChannel = StoreStream.getChannels().getChannel(source.channelId) ?: return false
        return ForwardingPolicy.destinationIssue(source, sourceChannel, channel, permissions) == null
    }

    private class AttachmentAdapter(
        private val onRemove: (Uri) -> Unit,
    ) : RecyclerView.Adapter<AttachmentAdapter.Holder>() {
        var items = emptyList<Uri>()
            set(value) {
                field = value
                notifyDataSetChanged()
            }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ViewImageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(binding, onRemove)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

        class Holder(
            private val binding: ViewImageBinding,
            private val onRemove: (Uri) -> Unit,
        ) : RecyclerView.ViewHolder(binding.root) {
            fun bind(uri: Uri) {
                (binding.root as VitoImageView).setImageURI(uri)
                binding.root.contentDescription = binding.root.context.getString(R.string.attachment_utilities_remove)
                binding.root.setOnClickListener { onRemove(uri) }
            }
        }
    }

    /** The modern destination list: one row per channel, DM or user, ticked with a checkbox. */
    private class DestinationAdapter(
        private val onToggle: (WidgetGlobalSearchModel.ItemDataPayload) -> Unit,
    ) : RecyclerView.Adapter<DestinationAdapter.Holder>() {
        private var items = emptyList<WidgetGlobalSearchModel.ItemDataPayload>()
        private var selected = emptySet<String>()

        fun submit(items: List<WidgetGlobalSearchModel.ItemDataPayload>, selected: Set<String>) {
            this.items = items
            this.selected = selected.toSet()
            notifyDataSetChanged()
        }

        fun setSelected(selected: Set<String>) {
            this.selected = selected.toSet()
            notifyItemRangeChanged(0, itemCount, PAYLOAD_CHECK)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            WidgetIncomingShareDestinationItemBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        )

        override fun onBindViewHolder(holder: Holder, position: Int) = onBindViewHolder(holder, position, mutableListOf())

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            val item = items[position]
            if (PAYLOAD_CHECK !in payloads) holder.bind(item, position == items.lastIndex, onToggle)
            holder.setChecked(item.key in selected)
        }

        class Holder(private val binding: WidgetIncomingShareDestinationItemBinding) : RecyclerView.ViewHolder(binding.root) {
            private var checked = false

            init {
                ViewCompat.setAccessibilityDelegate(binding.root, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isCheckable = true
                        info.isChecked = checked
                    }
                })
            }

            fun setChecked(value: Boolean) {
                checked = value
                binding.shareDestinationCheck.isChecked = value
            }

            fun bind(
                item: WidgetGlobalSearchModel.ItemDataPayload,
                last: Boolean,
                onToggle: (WidgetGlobalSearchModel.ItemDataPayload) -> Unit,
            ) {
                binding.root.setOnClickListener { onToggle(item) }
                binding.shareDestinationDivider.visibility = if (last) View.GONE else View.VISIBLE
                binding.shareDestinationBadge.visibility = View.GONE
                var subtitle: CharSequence? = null
                when (item) {
                    is WidgetGlobalSearchModel.ItemChannel -> {
                        val channel = item.channel
                        val guild = item.guild
                        binding.shareDestinationName.text = channel.getDisplayName().takeUnless(String::isBlank)
                            ?: item.matchedResult.value
                        if (guild == null || channel.guildId == 0L) {
                            showAvatar(IconUtils.getForChannel(channel))
                        } else {
                            showGuild(guild)
                            subtitle = item.parentChannel?.takeIf { channel.type in THREAD_TYPES }
                                ?.let { "#${it.name} \u2022 ${guild.name}" } ?: guild.name
                            binding.shareDestinationBadge.setImageResource(
                                if (channel.type in THREAD_TYPES) R.drawable.ic_thread_grey_18dp else R.drawable.ic_channel_text_grey_18dp,
                            )
                            binding.shareDestinationBadge.visibility = View.VISIBLE
                        }
                    }
                    is WidgetGlobalSearchModel.ItemUser -> {
                        showAvatar(IconUtils.getForUser(item.user))
                        binding.shareDestinationName.text = item.user.getDisplayName(friendNicknameResolver(item.user.id))
                    }
                    is WidgetGlobalSearchModel.ItemGuild -> {
                        showGuild(item.guild)
                        binding.shareDestinationName.text = item.guild.name
                    }
                    else -> Unit
                }
                binding.shareDestinationSubtitle.text = subtitle
                binding.shareDestinationSubtitle.visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            }

            private fun showAvatar(url: String?) {
                binding.shareDestinationGuild.visibility = View.GONE
                binding.shareDestinationAvatar.visibility = View.VISIBLE
                binding.shareDestinationAvatar.setImageURI(url)
            }

            /** The avatar stays laid out (invisible) so the channel badge keeps its anchor. */
            private fun showGuild(guild: Guild) {
                binding.shareDestinationAvatar.visibility = View.INVISIBLE
                binding.shareDestinationGuild.visibility = View.VISIBLE
                binding.shareDestinationGuild.configure(IconUtils.getForGuild(guild), guild.shortName)
            }
        }

        private companion object {
            const val PAYLOAD_CHECK = "check"
        }
    }

    private class SimpleTextWatcher(private val changed: (String) -> Unit) : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = changed(s?.toString().orEmpty())
        override fun afterTextChanged(s: android.text.Editable?) = Unit
    }

    companion object {
        /**
         * Opens the share screen in its own [com.discord.app.AppActivity], as the reference's
         * `AppActivity.AppAction` host does, so it gets the app theme, system-bar insets and Back.
         * Read grants on the shared uris are passed on, since they were given to the caller.
         */
        fun launch(context: Context, content: ShareUtils.SharedContent) {
            val extras = Intent().putExtras(
                bundleOf(
                    ARG_TEXT to content.text,
                    ARG_SUBJECT to content.subject,
                    ARG_URIS to ArrayList(content.uris.map(Uri::toString)),
                    ARG_DIRECT_SHARE_ID to (content.directShareId ?: 0L),
                ),
            )
            content.uris.firstOrNull()?.let { first ->
                extras.clipData = ClipData.newRawUri(null, first).apply {
                    content.uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                extras.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            AppScreenRouter.launch(context, WidgetIncomingShare::class.java, extras)
        }

        fun launchForward(context: Context, message: Message) = AppScreenRouter.launch(
            context,
            WidgetIncomingShare::class.java,
            Intent()
                .putExtra(ARG_FORWARD_CHANNEL_ID, message.channelId)
                .putExtra(ARG_FORWARD_MESSAGE_ID, message.id),
        )

        internal fun canSend(
            selected: Boolean,
            comment: String,
            attachmentCount: Int,
            forwarding: Boolean = false,
        ): Boolean = selected && (forwarding || comment.isNotBlank() || attachmentCount > 0)

        private fun isPremium(tier: PremiumTier) = tier in setOf(
            PremiumTier.TIER_0,
            PremiumTier.TIER_1,
            PremiumTier.TIER_2,
        )

        private fun isSendableChannel(channel: Channel) = channel.type in SENDABLE_TYPES

        private fun canSendInChannel(channel: Channel, permissions: Long?): Boolean {
            if (channel.guildId == 0L) return true
            val required = if (channel.type in THREAD_TYPES) Permission.SEND_MESSAGES_IN_THREADS else Permission.SEND_MESSAGES
            return permissions?.and(required) != 0L
        }

        private val SENDABLE_TYPES = setOf(
            Channel.GUILD_TEXT,
            Channel.DM,
            Channel.GROUP_DM,
            Channel.GUILD_ANNOUNCEMENT,
            Channel.ANNOUNCEMENT_THREAD,
            Channel.PUBLIC_THREAD,
            Channel.PRIVATE_THREAD,
        )
        private val THREAD_TYPES = setOf(Channel.ANNOUNCEMENT_THREAD, Channel.PUBLIC_THREAD, Channel.PRIVATE_THREAD)

        private const val DISABLED_SEND_ALPHA = 0.4f
        private const val BYTES_PER_MEGABYTE = 1024L * 1024L
        private const val ARG_TEXT = "text"
        private const val ARG_SUBJECT = "subject"
        private const val ARG_URIS = "uris"
        private const val ARG_DIRECT_SHARE_ID = "direct_share_id"
        private const val ARG_FORWARD_CHANNEL_ID = "forward_channel_id"
        private const val ARG_FORWARD_MESSAGE_ID = "forward_message_id"
    }
}
