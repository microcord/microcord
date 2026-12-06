package com.discord.widgets.servers.automod

import android.os.Bundle
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.getDisplayNameOrDefault
import com.discord.api.channel.isThread
import com.discord.app.AppBottomSheet
import com.discord.databinding.WidgetAutomodListSheetBinding
import com.discord.databinding.WidgetAutomodTextSheetBinding
import com.discord.stores.StoreStream
import com.discord.views.CheckedSetting

/** Manticord: edits one of an AutoMod rule's text lists, or its custom block message. */
class AutoModTextSheet : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.widget_automod_text_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetAutomodTextSheetBinding.bind(view)
        val args = argumentsOrDefault
        binding.automodSheetTitle.text = args.getString(ARG_TITLE)
        binding.automodSheetHint.text = args.getString(ARG_HINT)
        binding.automodSheetHint.isVisible = !args.getString(ARG_HINT).isNullOrEmpty()
        val input = requireNotNull(binding.automodSheetInput.editText)
        args.getInt(ARG_MAX_LENGTH).takeIf { it > 0 }?.let { input.filters = arrayOf(InputFilter.LengthFilter(it)) }
        if (savedInstanceState == null) input.setText(args.getString(ARG_TEXT))
        binding.automodSheetSave.setOnClickListener {
            setFragmentResult(args.getString(ARG_REQUEST_KEY).orEmpty(), bundleOf(RESULT_TEXT to input.text?.toString().orEmpty()))
            dismiss()
        }
    }

    companion object {
        private const val ARG_REQUEST_KEY = "request_key"
        private const val ARG_TITLE = "title"
        private const val ARG_HINT = "hint"
        private const val ARG_TEXT = "text"
        private const val ARG_MAX_LENGTH = "max_length"
        const val RESULT_TEXT = "text"

        fun show(fragment: Fragment, requestKey: String, title: String, hint: String?, text: String, maxLength: Int = 0) =
            AutoModTextSheet().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey, ARG_TITLE to title, ARG_HINT to hint, ARG_TEXT to text,
                    ARG_MAX_LENGTH to maxLength,
                )
            }.show(fragment.parentFragmentManager, AutoModTextSheet::class.java.name)
    }
}

/** Manticord: the timeout a keyword or mention rule gives, or none to drop the response. */
class AutoModTimeoutSheet : AppBottomSheet() {
    override fun getContentViewResId() = R.layout.widget_automod_list_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetAutomodListSheetBinding.bind(view)
        binding.automodSheetTitle.setText(R.string.automod_timeout_title)
        // The list sheet is laid out to fill a tall sheet; this one only needs its rows.
        binding.automodSheetItems.parent.let { (it as View).layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT }
        view.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val selected = argumentsOrDefault.getInt(ARG_SECONDS)
        val options = listOf(0 to R.string.none) + AutoModRules.TIMEOUT_DURATIONS
        options.forEach { (seconds, label) ->
            val row = LayoutInflater.from(view.context)
                .inflate(R.layout.widget_automod_radio_item, binding.automodSheetItems, false) as CheckedSetting
            row.setText(getString(label))
            row.setChecked(seconds == selected)
            row.setContainerClickListener {
                setFragmentResult(argumentsOrDefault.getString(ARG_REQUEST_KEY).orEmpty(), bundleOf(RESULT_SECONDS to seconds))
                dismiss()
            }
            binding.automodSheetItems.addView(row)
        }
    }

    companion object {
        private const val ARG_REQUEST_KEY = "request_key"
        private const val ARG_SECONDS = "seconds"
        const val RESULT_SECONDS = "seconds"

        fun show(fragment: Fragment, requestKey: String, seconds: Int) = AutoModTimeoutSheet().apply {
            arguments = bundleOf(ARG_REQUEST_KEY to requestKey, ARG_SECONDS to seconds)
        }.show(fragment.parentFragmentManager, AutoModTimeoutSheet::class.java.name)
    }
}

/** Manticord: the roles, or the channels, an AutoMod rule leaves alone. */
class AutoModExemptSheet : AppBottomSheet() {
    private val selected = LinkedHashSet<Long>()

    override fun getContentViewResId() = R.layout.widget_automod_list_sheet

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = WidgetAutomodListSheetBinding.bind(view)
        val args = argumentsOrDefault
        val roles = args.getBoolean(ARG_ROLES)
        val guildId = args.getLong(ARG_GUILD_ID)
        selected += (savedInstanceState?.getLongArray(STATE_SELECTED) ?: args.getLongArray(ARG_SELECTED) ?: LongArray(0)).toList()
        // Without explicit params the base sheet wraps its content and the list gets no height.
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.85f).toInt(),
        )
        setBottomSheetCollapsedStateDisabled()
        binding.automodSheetTitle.setText(if (roles) R.string.roles else R.string.channels)
        binding.automodSheetSearch.isVisible = true
        binding.automodSheetSave.isVisible = true

        val items = if (roles) roleItems(guildId) else channelItems(guildId)
        val rows = items.map { (id, label) ->
            (LayoutInflater.from(view.context)
                .inflate(R.layout.widget_automod_check_item, binding.automodSheetItems, false) as CheckedSetting).apply {
                setText(label)
                setChecked(id in selected)
                setOnCheckedListener { checked -> if (checked) selected += id else selected -= id }
                binding.automodSheetItems.addView(this)
            } to label
        }
        binding.automodSheetSearch.editText?.doAfterTextChanged { query ->
            val text = query?.toString()?.trim().orEmpty()
            rows.forEach { (row, label) -> row.isVisible = text.isEmpty() || label.contains(text, ignoreCase = true) }
        }
        binding.automodSheetSave.setOnClickListener {
            setFragmentResult(args.getString(ARG_REQUEST_KEY).orEmpty(), bundleOf(RESULT_IDS to selected.toLongArray()))
            dismiss()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray(STATE_SELECTED, selected.toLongArray())
    }

    /** Every role but @everyone, highest first. */
    private fun roleItems(guildId: Long) = StoreStream.getGuilds().getRoles()[guildId].orEmpty().values
        .filter { it.id != guildId }
        .sortedByDescending { it.position }
        .map { it.id to it.name }

    /** Categories and the channels messages are sent in; exempting a category covers its channels. */
    private fun channelItems(guildId: Long) = StoreStream.getChannels().getChannelsForGuild(guildId).values
        .filter { !it.isThread() && it.type in EXEMPTABLE_CHANNEL_TYPES }
        .sortedWith(compareBy({ it.type != Channel.CATEGORY }, { it.position }))
        .map { it.id to it.getDisplayNameOrDefault(requireContext(), includePrefix = true) }

    companion object {
        private const val ARG_REQUEST_KEY = "request_key"
        private const val ARG_GUILD_ID = "guild_id"
        private const val ARG_ROLES = "roles"
        private const val ARG_SELECTED = "selected"
        private const val STATE_SELECTED = "selected"
        const val RESULT_IDS = "ids"

        private val EXEMPTABLE_CHANNEL_TYPES = setOf(
            Channel.CATEGORY, Channel.GUILD_TEXT, Channel.GUILD_ANNOUNCEMENT, Channel.GUILD_FORUM,
            Channel.GUILD_MEDIA, Channel.GUILD_VOICE, Channel.GUILD_STAGE_VOICE,
        )

        fun show(fragment: Fragment, requestKey: String, guildId: Long, roles: Boolean, selected: List<Long>) =
            AutoModExemptSheet().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey, ARG_GUILD_ID to guildId, ARG_ROLES to roles,
                    ARG_SELECTED to selected.toLongArray(),
                )
            }.show(fragment.parentFragmentManager, AutoModExemptSheet::class.java.name)
    }
}
