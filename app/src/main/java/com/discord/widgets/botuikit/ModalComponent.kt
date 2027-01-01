package com.discord.widgets.botuikit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.botuikit.ActionRowComponent
import com.discord.api.botuikit.CheckboxComponent
import com.discord.api.botuikit.CheckboxGroupComponent
import com.discord.api.botuikit.Component
import com.discord.api.botuikit.ComponentOption
import com.discord.api.botuikit.ComponentType
import com.discord.api.botuikit.FileUploadComponent
import com.discord.api.botuikit.LabelComponent
import com.discord.api.botuikit.RadioGroupComponent
import com.discord.api.botuikit.SelectComponent
import com.discord.api.botuikit.SelectItem
import com.discord.api.botuikit.TextComponent
import com.discord.api.botuikit.TextDisplayComponent
import com.discord.api.botuikit.TextStyle
import com.discord.api.interaction.InteractionModalCreate
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.databinding.BotUikitModalCheckboxBinding
import com.discord.databinding.BotUikitModalFileUploadBinding
import com.discord.databinding.BotUikitModalLabelBinding
import com.discord.databinding.BotUikitModalSelectBinding
import com.discord.databinding.BotUikitModalTextDisplayBinding
import com.discord.databinding.BotUikitTextInputBinding
import com.discord.databinding.ViewInteractionModalBinding
import com.discord.i18n.i18nFormat
import com.discord.i18n.setI18nText
import com.discord.models.message.Message
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreApplicationInteractions
import com.discord.stores.StoreStream
import com.discord.utilities.attachments.AttachmentLimits
import com.discord.utilities.attachments.UploadAttachment
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.dimen.dpToPixels
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.rest.FileUpload
import com.discord.utilities.rest.SendUtils
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.textprocessing.DiscordParser
import com.discord.utilities.textprocessing.MessageTextRenderer
import com.discord.utilities.view.extensions.addBindedTextWatcher
import com.discord.widgets.botuikit.views.select.ComponentContext
import com.discord.widgets.botuikit.views.select.SelectComponentBottomSheet
import com.discord.widgets.botuikit.views.select.SnowflakeSelectOptions
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import rx.subscriptions.CompositeSubscription

class ModalComponent : AppFragment(R.layout.view_interaction_modal) {

    private var sentNonce: String? = null
    private var binding: ViewInteractionModalBinding? = null
    private val fields = mutableListOf<ModalField>()
    private val selections = mutableMapOf<String, SelectionField>()
    private val fileFields = mutableMapOf<String, FileField>()
    // Opening a picker pauses the fragment. Keep other file reads alive until the view is destroyed.
    private val fileReads = CompositeSubscription()
    private var activeFileField: FileField? = null
    private var restoredState: Bundle? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val field = activeFileField ?: return@registerForActivityResult
        activeFileField = null
        val free = (field.max - field.attachments.size).coerceAtLeast(0)
        val added = uris.distinct().filterNot { uri -> field.attachments.any { it.uri == uri } }.take(free)
        if (added.isNotEmpty()) loadFiles(field, added)
    }

    @Suppress("DEPRECATION")
    private val options: Options
        get() = requireNotNull(arguments?.getParcelable(EXTRA_OPTIONS))

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        restoredState = savedInstanceState
        super.onViewCreated(view, savedInstanceState)
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = ViewInteractionModalBinding.bind(view).also { this.binding = it }
        val modal = options.modal
        // Every instance of a field layout shares view IDs. Restore only by component custom_id.
        binding.components.isSaveFromParentEnabled = false

        binding.title.text = modal.title
        binding.icon.contentDescription = modal.application.name
        modal.application.icon?.let { icon ->
            IconUtils.setIcon(binding.icon, IconUtils.getApplicationIcon(modal.application.id, icon))
        }
        binding.warning.setI18nText(
            R.string.interaction_form_submission_application,
            "applicationName" to modal.application.name,
        )

        parentFragmentManager.setFragmentResultListener(
            SelectComponentBottomSheet.RESULT_KEY,
            viewLifecycleOwner,
        ) { _, result ->
            val customId = result.getString(SelectComponentBottomSheet.RESULT_CUSTOM_ID) ?: return@setFragmentResultListener
            selections[customId]?.apply {
                values = result.getStringArrayList(SelectComponentBottomSheet.RESULT_VALUES).orEmpty()
                refresh()
            }
        }

        fields.clear()
        selections.clear()
        fileFields.clear()
        modal.components.mapNotNullTo(fields, ::createField)
        restoreFields()
        fields.forEach { binding.components.addView(it.root) }

        binding.close.setOnClickListener { activity?.finish() }
        binding.submit.setOnClickListener {
            val invalid = fields.filterNot(ModalField::validate)
            if (invalid.isNotEmpty()) {
                binding.componentsScroll.smoothScrollTo(0, invalid.first().root.top)
                return@setOnClickListener
            }
            submit(fields, modal)
        }
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        StoreStream.getInteractions().observeSentInteractions()
            .ui(this)
            .appSubscribe(ModalComponent::class.java) { interactions ->
                when (completion(sentNonce, interactions)) {
                    Completion.FAILURE -> {
                        sentNonce = null
                        binding?.error?.visibility = View.VISIBLE
                        binding?.submit?.isEnabled = true
                    }

                    Completion.SUCCESS -> activity?.finish()
                    null -> Unit
                }
            }
    }

    override fun onDestroyView() {
        fileReads.clear()
        fields.clear()
        selections.clear()
        fileFields.clear()
        activeFileField = null
        restoredState = null
        binding = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        fields.flatMap(ModalField::flatten).forEach { field ->
            when (field) {
                is TextField -> outState.putString(stateKey(field.component.customId), field.input.editText.text?.toString())
                is SelectionField -> outState.putStringArrayList(stateKey(field.customId), ArrayList(field.values))
                is CheckboxField -> outState.putBoolean(stateKey(field.component.customId), field.checkbox.isChecked)
                is FileField -> outState.putStringArrayList(
                    stateKey(field.component.customId),
                    ArrayList(
                        (field.attachments.map(UploadAttachment::uri) + field.pendingUris)
                            .map(Uri::toString),
                    ),
                )
                else -> Unit
            }
        }
        activeFileField?.let { outState.putString(STATE_ACTIVE_FILE, it.component.customId) }
    }

    private fun createField(component: Component): ModalField? = when (component) {
        is ActionRowComponent -> component.components.firstOrNull()?.let(::createField)?.let { child ->
            LayoutField(
                component,
                child.root,
                child,
                wrapsSingleComponent = false,
            )
        }
        is LabelComponent -> createField(component.component)?.let { child ->
            val label = BotUikitModalLabelBinding.inflate(LayoutInflater.from(requireContext()))
            label.label.text = labelText(component.label, child.required)
            label.description.text = component.description
            label.description.visibility = if (component.description.isNullOrBlank()) View.GONE else View.VISIBLE
            if (child is TextField) child.input.label.visibility = View.GONE
            if (child is CheckboxField) {
                child.checkbox.text = component.label
                label.label.visibility = View.GONE
            }
            child.errorView = label.error
            label.component.addView(child.root)
            LayoutField(component, label.root, child, wrapsSingleComponent = true)
        }
        is TextDisplayComponent -> {
            val display = BotUikitModalTextDisplayBinding.inflate(LayoutInflater.from(requireContext()))
            val rendered = MessageTextRenderer.render(
                Message(id = -options.modal.id, content = component.content),
                display.content,
                parserOptions = DiscordParser.ParserOptions.DEFAULT,
            )
            display.content.setDraweeSpanStringBuilder(rendered.text)
            ContentField(component, display.root)
        }
        is TextComponent -> TextField(component, createInput(component))
        is SelectComponent -> selectionField(component)
        is RadioGroupComponent -> selectionField(component)
        is CheckboxGroupComponent -> selectionField(component)
        is CheckboxComponent -> {
            val checkbox = BotUikitModalCheckboxBinding.inflate(LayoutInflater.from(requireContext()))
            checkbox.checkbox.isChecked = component.default == true
            CheckboxField(component, checkbox.root, checkbox.checkbox)
        }
        is FileUploadComponent -> {
            val upload = BotUikitModalFileUploadBinding.inflate(LayoutInflater.from(requireContext()))
            FileField(component, upload).also { field ->
                fileFields[component.customId] = field
                upload.upload.setOnClickListener {
                    activeFileField = field
                    filePicker.launch(field.mimeTypes())
                }
            }
        }
        else -> null
    }

    /** Required fields carry Discord's red asterisk. */
    private fun labelText(label: String?, required: Boolean): CharSequence = buildSpannedString {
        append(label.orEmpty())
        if (required) {
            color(ColorCompat.getThemedColor(requireContext(), R.attr.colorTextDanger)) { append(" *") }
        }
    }

    private fun createInput(component: TextComponent): BotUikitTextInputBinding =
        BotUikitTextInputBinding.inflate(LayoutInflater.from(requireContext())).apply {
            label.text = labelText(component.label, component.required == true)
            layout.counterMaxLength = component.maxLength ?: MAX_TEXT_LENGTH
            layout.addBindedTextWatcher(this@ModalComponent) { layout.error = null }
            editText.setText(component.value)
            editText.hint = component.placeholder
            if (component.style == TextStyle.PARAGRAPH) {
                editText.maxLines = 5
                editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                editText.minHeight = dpToPixels(96)
            } else {
                editText.maxLines = 1
                editText.inputType = InputType.TYPE_CLASS_TEXT
            }
        }

    private fun selectionField(component: SelectComponent): SelectionField = SelectionField(
        type = component.type,
        id = component.id,
        customId = component.customId,
        placeholder = component.placeholder ?: getString(R.string.select),
        required = component.required == true,
        min = component.minValues ?: 1,
        max = component.maxValues ?: 1,
        options = selectOptions(component),
        values = component.defaultValues.orEmpty().map { it.id.toString() }
            .ifEmpty { component.options.orEmpty().filter { it.default }.map(SelectItem::value) },
        singleValue = false,
    ).register()

    private fun selectionField(component: RadioGroupComponent): SelectionField = SelectionField(
        type = component.type,
        id = component.id,
        customId = component.customId,
        placeholder = getString(R.string.select),
        required = component.required == true,
        min = 1,
        max = 1,
        options = component.options.map { it.toSelectItem() },
        values = component.options.filter { it.default == true }.map(ComponentOption::value),
        singleValue = true,
    ).register()

    private fun selectionField(component: CheckboxGroupComponent): SelectionField = SelectionField(
        type = component.type,
        id = component.id,
        customId = component.customId,
        placeholder = getString(R.string.select),
        required = component.required == true,
        min = component.minValues ?: 1,
        max = component.maxValues ?: component.options.size,
        options = component.options.map { it.toSelectItem() },
        values = component.options.filter { it.default == true }.map(ComponentOption::value),
        singleValue = false,
    ).register()

    private fun SelectionField.register() = apply {
        selections[customId] = this
        button.setOnClickListener { showSelection(this) }
        refresh()
    }

    private fun showSelection(field: SelectionField) {
        val modal = options.modal
        val sent = StoreStream.getInteractions().getSentInteraction(modal.nonce)
        SelectComponentBottomSheet.show(
            fragmentManager = parentFragmentManager,
            componentContext = ComponentContext(
                guildId = sent?.guildId,
                messageId = sent?.messageId ?: 0,
                channelId = sent?.channelId ?: 0,
                messageFlags = null,
                applicationId = modal.application.id,
            ),
            componentIndex = field.id ?: 0,
            customId = field.customId,
            placeholder = field.placeholder,
            min = if (field.required) field.min.coerceAtLeast(1) else 0,
            max = field.max,
            options = field.options,
            selectedItems = field.options.filter { it.value in field.values },
            emojiAnimationsEnabled = false,
            componentType = field.type,
        )
    }

    private fun selectOptions(component: SelectComponent): List<SelectItem> {
        if (component.type == ComponentType.SELECT) return component.options.orEmpty()
        val sent = StoreStream.getInteractions().getSentInteraction(options.modal.nonce)
        val guildId = sent?.guildId
        if (guildId == null) {
            if (component.type != ComponentType.USER_SELECT && component.type != ComponentType.MENTIONABLE_SELECT) return emptyList()
            val recipients = StoreStream.getChannels().getChannel(sent?.channelId ?: 0)?.recipientIds.orEmpty()
            return SnowflakeSelectOptions.users(recipients + StoreStream.getUsers().getMe().id)
        }
        return when (component.type) {
            ComponentType.USER_SELECT -> SnowflakeSelectOptions.members(guildId)
            ComponentType.ROLE_SELECT -> SnowflakeSelectOptions.roles(guildId)
            ComponentType.MENTIONABLE_SELECT ->
                SnowflakeSelectOptions.members(guildId) + SnowflakeSelectOptions.roles(guildId)
            ComponentType.CHANNEL_SELECT -> SnowflakeSelectOptions.channels(guildId) {
                component.channelTypes.isNullOrEmpty() || it.type in component.channelTypes
            }
            else -> emptyList()
        }
    }

    private fun loadFiles(field: FileField, uris: List<Uri>) {
        val resolver = requireContext().contentResolver
        field.pendingUris = uris
        field.refresh()
        binding?.submit?.isEnabled = false
        rx.Observable.from(uris)
            .map { uri ->
                UploadAttachment.from(
                    resolver,
                    id = 0,
                    uri = uri,
                    displayName = uri.lastPathSegment ?: "attachment",
                )
            }
            .toList()
            .restSubscribeOn(false)
            .ui()
            .appSubscribe(
                ModalComponent::class.java,
                subscriptionHandler = fileReads::add,
                errorHandler = {
                    finishLoading(field)
                    binding?.error?.isVisible = true
                },
            ) { attachments ->
                field.attachments = field.attachments + attachments
                finishLoading(field)
            }
    }

    private fun finishLoading(field: FileField) {
        field.pendingUris = emptyList()
        field.refresh()
        binding?.submit?.isEnabled = fileFields.values.all { it.pendingUris.isEmpty() }
    }

    private fun restoreFields() {
        val state = restoredState ?: return
        fields.flatMap(ModalField::flatten).forEach { field ->
            when (field) {
                is TextField -> state.getString(stateKey(field.component.customId))?.let(field.input.editText::setText)
                is SelectionField -> state.getStringArrayList(stateKey(field.customId))?.let {
                    field.values = it
                    field.refresh()
                }
                is CheckboxField -> if (state.containsKey(stateKey(field.component.customId))) {
                    field.checkbox.isChecked = state.getBoolean(stateKey(field.component.customId))
                }
                is FileField -> state.getStringArrayList(stateKey(field.component.customId))
                    ?.map(Uri::parse)
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { loadFiles(field, it) }
                else -> Unit
            }
        }
        activeFileField = state.getString(STATE_ACTIVE_FILE)?.let(fileFields::get)
    }

    private fun stateKey(customId: String) = "$STATE_FIELD_PREFIX$customId"

    private fun submit(fields: List<ModalField>, modal: InteractionModalCreate) {
        var nextId = 0L
        val attachments = fields.flatMap(ModalField::flatten).filterIsInstance<FileField>().flatMap { field ->
            field.attachments = field.attachments.map { it.copy(id = nextId++) }
            field.attachments
        }
        val components = fields.map(ModalField::payload)
        setSubmitting(true)
        if (attachments.isEmpty()) {
            send(modal, components, emptyList())
            return
        }
        val resolver = requireContext().contentResolver
        rx.Observable.fromCallable { SendUtils.buildUploads(resolver, attachments) }
            .restSubscribeOn(false)
            .ui()
            .appSubscribe(
                ModalComponent::class.java,
                subscriptionHandler = fileReads::add,
                errorHandler = { showSubmissionError() },
            ) { uploads -> send(modal, components, uploads) }
    }

    private fun send(
        modal: InteractionModalCreate,
        components: List<RestAPIParams.ModalInteractionDataComponent>,
        uploads: List<FileUpload>,
    ) {
        StoreStream.getInteractions().sendModalInteraction(
            modal,
            components,
            uploads,
            onNext = { sentNonce = it },
            onError = { view?.post(::showSubmissionError) },
        )
    }

    private fun setSubmitting(submitting: Boolean) {
        sentNonce = null
        binding?.error?.visibility = View.GONE
        binding?.submit?.isEnabled = !submitting
    }

    private fun showSubmissionError() {
        sentNonce = null
        binding?.error?.visibility = View.VISIBLE
        binding?.submit?.isEnabled = true
    }

    private fun ComponentOption.toSelectItem() =
        SelectItem(label, value, null, description, default == true)

    private sealed class ModalField(open val component: Component, open val root: View) {
        abstract fun payload(): RestAPIParams.ModalInteractionDataComponent
        open val required: Boolean = false
        /** Where a label shows this field's error; a bare button can only show an icon for it. */
        var errorView: TextView? = null
        open fun validate() = true
        protected fun showError(button: TextView, message: String?) {
            val view = errorView
            if (view == null) {
                button.error = message
            } else {
                view.text = message
                view.isVisible = message != null
            }
        }
        open fun flatten(): List<ModalField> = listOf(this)
    }

    private class LayoutField(
        override val component: Component,
        override val root: View,
        private val child: ModalField,
        private val wrapsSingleComponent: Boolean,
    ) : ModalField(component, root) {
        override fun payload() = RestAPIParams.ModalInteractionDataLayout(
            component.type,
            components = if (wrapsSingleComponent) null else listOf(child.payload()),
            component = if (wrapsSingleComponent) child.payload() else null,
        )
        override fun validate() = child.validate()
        override fun flatten() = listOf(this) + child.flatten()
    }

    private class ContentField(
        override val component: Component,
        override val root: View,
    ) : ModalField(component, root) {
        override fun payload() = RestAPIParams.ModalInteractionDataContent(component.type)
    }

    private class TextField(
        override val component: TextComponent,
        val input: BotUikitTextInputBinding,
    ) : ModalField(component, input.root) {
        override val required = component.required == true
        override fun payload() = RestAPIParams.ModalInteractionDataText(
            component.type,
            component.customId,
            input.editText.text?.toString().orEmpty(),
        )
        override fun validate(): Boolean {
            val value = input.editText.text?.toString().orEmpty()
            val valid = accepts(component, value)
            val context = input.root.context
            input.layout.error = when {
                valid -> null
                value.isEmpty() -> context.getString(R.string.member_verification_form_required_item)
                else -> context.i18nFormat(
                    R.string.form_length_error,
                    "min" to (component.minLength ?: 0),
                    "max" to (component.maxLength ?: MAX_TEXT_LENGTH),
                )
            }
            return valid
        }
    }

    private inner class SelectionField(
        val type: ComponentType,
        val id: Int?,
        val customId: String,
        val placeholder: String,
        override val required: Boolean,
        val min: Int,
        val max: Int,
        val options: List<SelectItem>,
        var values: List<String>,
        private val singleValue: Boolean,
    ) : ModalField(
        ComponentRef(type, id),
        BotUikitModalSelectBinding.inflate(LayoutInflater.from(requireContext())).root,
    ) {
        val button: MaterialButton = root as MaterialButton

        override fun payload(): RestAPIParams.ModalInteractionDataComponent = if (singleValue) {
            RestAPIParams.ModalInteractionDataText(type, customId, values.firstOrNull())
        } else {
            RestAPIParams.ModalInteractionDataValues(type, customId, values)
        }

        override fun validate(): Boolean {
            val valid = acceptsCount(values.size, required, min, max)
            showError(
                button,
                when {
                    valid -> null
                    values.isEmpty() -> getString(R.string.member_verification_form_required_item)
                    else -> getString(R.string.component_modal_selection_required, min.coerceAtLeast(1), max)
                },
            )
            return valid
        }

        fun refresh() {
            val labels = options.filter { it.value in values }.map(SelectItem::label)
            button.text = when {
                values.isEmpty() -> placeholder
                labels.size == values.size -> labels.joinToString()
                // A default can name someone this client has not loaded.
                else -> getString(R.string.component_modal_selection_count, values.size)
            }
            showError(button, null)
        }
    }

    private data class ComponentRef(
        override val type: ComponentType,
        override val id: Int?,
    ) : Component

    private class CheckboxField(
        override val component: CheckboxComponent,
        override val root: View,
        val checkbox: MaterialCheckBox,
    ) : ModalField(component, root) {
        override fun payload() = RestAPIParams.ModalInteractionDataBoolean(
            component.type,
            component.customId,
            checkbox.isChecked,
        )
    }

    private inner class FileField(
        override val component: FileUploadComponent,
        private val binding: BotUikitModalFileUploadBinding,
    ) : ModalField(component, binding.root) {
        override val required = component.required == true
        val min = component.minValues ?: 1
        val max = component.maxValues ?: 10
        var attachments: List<UploadAttachment> = emptyList()
        var pendingUris: List<Uri> = emptyList()

        override fun payload() = RestAPIParams.ModalInteractionDataValues(
            component.type,
            component.customId,
            attachments.map { it.id.toString() },
        )

        override fun validate(): Boolean {
            val error = if (!acceptsCount(attachments.size, required, min, max)) {
                if (attachments.isEmpty()) getString(R.string.member_verification_form_required_item)
                else getString(R.string.component_modal_files_required, min.coerceAtLeast(1), max)
            } else {
                attachmentError()
            }
            showError(binding.upload, error)
            return error == null
        }

        fun refresh() {
            binding.upload.isEnabled = pendingUris.isEmpty() && attachments.size < max
            binding.files.removeAllViews()
            attachments.forEach { attachment ->
                BotUikitModalSelectBinding.inflate(layoutInflater, binding.files, true).select.apply {
                    text = attachment.fileName
                    setIconResource(R.drawable.ic_close_24dp)
                    contentDescription = "${getString(R.string.remove)} ${attachment.fileName}"
                    setOnClickListener {
                        attachments = attachments - attachment
                        refresh()
                    }
                }
            }
            showError(binding.upload, attachmentError())
        }

        private fun attachmentError(): String? {
            val guildId = StoreStream.getInteractions().getSentInteraction(options.modal.nonce)?.guildId
            val maxSize = AttachmentLimits.maxFileSize(
                StoreStream.getUsers().getMe(),
                guildId?.let(StoreStream.getGuilds()::getGuild),
            )
            return when {
                !attachments.all(::accepts) -> getString(R.string.component_modal_file_type_invalid)
                attachments.any { it.size > maxSize } -> requireContext().i18nFormat(
                    R.string.upload_area_too_large_help,
                    "maxSize" to "${maxSize / (1024 * 1024)} MB",
                ).toString()
                else -> null
            }
        }

        fun mimeTypes(): Array<String> {
            val filters = component.fileTypes.orEmpty()
            if (filters.isEmpty() || filters.any { it.startsWith('.') }) return arrayOf("*/*")
            return filters.mapNotNull {
                when (it) {
                    "image" -> "image/*"
                    "video" -> "video/*"
                    "audio" -> "audio/*"
                    else -> null
                }
            }.distinct().ifEmpty { listOf("*/*") }.toTypedArray()
        }

        private fun accepts(attachment: UploadAttachment): Boolean {
            val filters = component.fileTypes.orEmpty()
            if (filters.isEmpty()) return true
            val name = attachment.fileName.lowercase()
            return filters.any { filter ->
                when (filter) {
                    "image" -> IMAGE_EXTENSIONS.any(name::endsWith)
                    "video" -> VIDEO_EXTENSIONS.any(name::endsWith)
                    "audio" -> AUDIO_EXTENSIONS.any(name::endsWith)
                    else -> filter.startsWith('.') && name.endsWith(filter.lowercase())
                }
            }
        }
    }

    data class Options(val modal: InteractionModalCreate) : Parcelable {
        override fun describeContents() = 0

        override fun writeToParcel(parcel: Parcel, flags: Int) = parcel.writeSerializable(modal)

        companion object CREATOR : Parcelable.Creator<Options> {
            @Suppress("DEPRECATION")
            override fun createFromParcel(parcel: Parcel) =
                Options(requireNotNull(parcel.readSerializable() as? InteractionModalCreate))

            override fun newArray(size: Int): Array<Options?> = arrayOfNulls(size)
        }
    }

    internal enum class Completion { FAILURE, SUCCESS }

    companion object {
        private const val EXTRA_OPTIONS = "extra_options"

        fun show(context: Context, options: Options) {
            AppScreenRouter.launch(
                context,
                ModalComponent::class.java,
                Intent().putExtra(EXTRA_OPTIONS, options),
            )
        }

        fun autoOpen(host: AppFragment) {
            StoreStream.getInteractions().observeModalCreate()
                .ui(host)
                .appSubscribe(host.javaClass) { modal ->
                    host.context?.let { show(it, Options(modal)) }
                }
        }

        /**
         * As in React Native, a field is optional unless `required` is `true` (the gateway can leave
         * it out), and the minimum only applies once something has been filled in.
         */
        internal fun accepts(component: TextComponent, value: String): Boolean = acceptsCount(
            value.length,
            component.required == true,
            component.minLength ?: 0,
            component.maxLength ?: MAX_TEXT_LENGTH,
        )

        internal fun acceptsCount(count: Int, required: Boolean, min: Int, max: Int): Boolean =
            if (count == 0) !required else count in min..max

        internal fun completion(
            nonce: String?,
            interactions: Map<String, StoreApplicationInteractions.SentInteraction>,
        ): Completion? = when (nonce?.let(interactions::get)?.state) {
            StoreApplicationInteractions.SentInteractionState.FAILURE -> Completion.FAILURE
            StoreApplicationInteractions.SentInteractionState.SUCCESS -> Completion.SUCCESS
            else -> null
        }

        private const val MAX_TEXT_LENGTH = 4000
        private const val STATE_ACTIVE_FILE = "modal_active_file"
        private const val STATE_FIELD_PREFIX = "modal_field:"
        private val IMAGE_EXTENSIONS = setOf(".png", ".gif", ".jpg", ".jpeg", ".jfif", ".webp", ".avif")
        private val VIDEO_EXTENSIONS = setOf(".mp4", ".mov", ".qt", ".webm")
        private val AUDIO_EXTENSIONS = setOf(".mp3", ".m4a", ".wav", ".ogg", ".opus", ".flac")
    }
}
