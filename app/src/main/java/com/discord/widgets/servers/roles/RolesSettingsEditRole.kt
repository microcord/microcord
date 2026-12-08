package com.discord.widgets.servers.roles

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.discord.R
import com.discord.api.guild.GuildFeature
import com.discord.api.role.GuildRole
import com.discord.api.role.GuildRoleColors
import com.discord.app.AppFragment
import com.discord.app.AppToast
import com.discord.databinding.RolesSettingsEditRoleBinding
import com.discord.i18n.I18nSpans
import com.discord.i18n.i18nFormat
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.views.CheckedSetting
import com.discord.widgets.notice.WidgetNoticeDialog
import com.discord.widgets.servers.RoleColorPickerDialog
import com.discord.widgets.settings.SettingsNavigation
import rx.Observable

/**
 * Manticord: React Native's role editor (`GuildSettingsRoleEdit`, Display section).
 *
 * Edits are held locally until Save, which appears once anything differs from the role and sends
 * the whole Display section in one PATCH, then returns, as RN's does. Leaving with unsaved edits
 * asks whether to save them. Permissions and Members open as their own screens, each with its own
 * save. RN's Links (connection requirements) sub-screen is not ported.
 */
class RolesSettingsEditRole : AppFragment(R.layout.roles_settings_edit_role) {
    private val guildId get() = mostRecentIntent.getLongExtra(EXTRA_GUILD_ID, 0L)
    private val roleId get() = mostRecentIntent.getLongExtra(EXTRA_ROLE_ID, 0L)
    private var _binding: RolesSettingsEditRoleBinding? = null
    private val binding get() = requireNotNull(_binding)
    private var model: Model? = null
    private var original: Draft? = null
    private var draft: Draft? = null
    private var saving = false
    private var leaving = false

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = RolesSettingsEditRoleBinding.bind(view)
        setActionBarDisplayHomeAsUpEnabled()?.setNavigationOnClickListener {
            if (!handleBackPress()) appActivity?.onBackPressed()
        }
        setActionBarOptionsMenu(R.menu.menu_roles_settings_save, onSelected = { save() })
        setOnBackPressed(::handleBackPress)
        binding.rolesEditMentionable.setText(I18nSpans.render(getString(R.string.roles_settings_mentionable)))
        binding.rolesEditName.editText?.doAfterTextChanged { text ->
            draft = draft?.copy(name = text?.toString().orEmpty())
            renderSave()
        }
        binding.rolesEditColor.setOnClickListener { pickColor() }
        binding.rolesEditPermissions.setOnClickListener { RolesSettingsPermissions.launch(it.context, guildId, roleId) }
        binding.rolesEditMembers.setOnClickListener { RolesSettingsMembers.launch(it.context, guildId, roleId) }
        binding.rolesEditDelete.setOnClickListener { confirmDelete() }
        parentFragmentManager.setFragmentResultListener(RoleColorPickerDialog.REQUEST_KEY, viewLifecycleOwner) { _, result ->
            val picked = result.getIntArray(RoleColorPickerDialog.RESULT_COLORS) ?: return@setFragmentResultListener
            draft = draft?.withColors(picked.toList())
            render()
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        Model.observe(guildId, roleId).computationLatest().ui(this).appSubscribe(javaClass) { next ->
            if (next == null) {
                if (!leaving) appActivity?.finish()
                return@appSubscribe
            }
            model = next
            val fresh = Draft.of(next.role)
            // A role changed elsewhere replaces only the fields this screen has not touched.
            val current = draft
            draft = if (current == null || current == original) fresh else current
            original = fresh
            render()
        }
    }

    private fun render() {
        val binding = _binding ?: return
        val model = model ?: return
        val draft = draft ?: return
        val context = binding.root.context
        val editable = !model.locked
        setActionBarTitle(model.role.name)
        setActionBarSubtitle(R.string.roles_settings_edit_subtitle)
        binding.rolesEditManagedWarning.isVisible = model.role.managed
        binding.rolesEditName.editText?.let { input ->
            if (input.text?.toString() != draft.name) input.setText(draft.name)
            input.isEnabled = editable
        }
        binding.rolesEditColor.isEnabled = editable
        binding.rolesEditColor.alpha = if (editable) 1f else DISABLED_ALPHA
        val gradient = draft.colors?.secondaryColor != null
        binding.rolesEditColorValue.text = if (gradient) {
            "[${hex(draft.colors?.primaryColor ?: 0)}, ${hex(draft.colors?.secondaryColor ?: 0)}]"
        } else {
            hex(draft.color)
        }
        binding.rolesEditColorSwatch.background = GradientDrawable().apply {
            cornerRadius = SWATCH_RADIUS_DP * context.resources.displayMetrics.density
            val stops = draft.swatchColors()
            if (stops.size > 1) {
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                colors = stops.toIntArray()
            } else {
                setColor(stops.single())
            }
        }
        binding.rolesEditIconGroup.isVisible = model.canUseRoleIcons
        val hasIcon = !model.role.icon.isNullOrEmpty() || !model.role.unicodeEmoji.isNullOrEmpty()
        binding.rolesEditIcon.isVisible = hasIcon
        binding.rolesEditIconPlaceholder.isVisible = !hasIcon
        if (hasIcon) binding.rolesEditIcon.setRole(model.role, guildId)
        bindSwitch(binding.rolesEditHoist, draft.hoist, editable) { this.draft = this.draft?.copy(hoist = it) }
        bindSwitch(binding.rolesEditMentionable, draft.mentionable, editable) { this.draft = this.draft?.copy(mentionable = it) }
        binding.rolesEditDeleteGroup.isVisible = editable && !model.role.managed
        renderSave()
    }

    private fun bindSwitch(setting: CheckedSetting, checked: Boolean, editable: Boolean, onChange: (Boolean) -> Unit) {
        setting.setChecked(checked, false)
        if (editable) {
            setting.setContainerClickListener { setting.setChecked(!setting.isChecked, true) }
            setting.setOnCheckedListener {
                onChange(it)
                renderSave()
            }
        } else {
            setting.setOnCheckedListener(null)
            setting.setDisabledTooltip(R.string.help_role_locked)
        }
    }

    private fun renderSave() {
        appActivity?.toolbar?.menu?.findItem(R.id.menu_roles_settings_save_changes)?.isVisible =
            !saving && draft != null && draft != original
    }

    private fun pickColor() {
        val draft = draft ?: return
        hideKeyboard()
        val colors = draft.colors
        if (colors?.secondaryColor != null) {
            RoleColorPickerDialog.showMulti(
                parentFragmentManager,
                listOfNotNull(colors.primaryColor, colors.secondaryColor, colors.tertiaryColor),
                R.string.roles_settings_role_color,
            )
        } else {
            RoleColorPickerDialog.show(parentFragmentManager, draft.color, R.string.roles_settings_role_color)
        }
    }

    private fun save(onSaved: () -> Unit = ::leave) {
        val draft = draft ?: return
        if (saving) return
        saving = true
        renderSave()
        binding.rolesEditDimmer.setDimmed(true)
        RestAPI.api.updateRole(guildId, roleId, draft.body(roleId))
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    saving = false
                    renderSave()
                    AppToast.show(context, R.string.error_occurred_try_again)
                },
                onTerminated = { _binding?.rolesEditDimmer?.setDimmed(false) },
                onCompleted = {
                    saving = false
                    original = draft
                    AppToast.show(context, R.string.roles_settings_changes_saved)
                    onSaved()
                },
            ) { }
    }

    private fun confirmDelete() {
        val role = model?.role ?: return
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = requireContext().i18nFormat(R.string.roles_settings_delete_title, "name" to role.name),
            bodyText = getString(R.string.roles_settings_delete_body),
            okText = getString(R.string.remove),
            cancelText = getString(R.string.cancel),
            listenerMap = mapOf(R.id.notice_ok to { _: View -> delete() }),
        )
    }

    private fun delete() {
        if (saving) return
        saving = true
        RestAPI.api.deleteRole(guildId, roleId)
            .restSubscribeOn(retry = false)
            .ui(this)
            .appSubscribe(
                javaClass,
                errorHandler = {
                    saving = false
                    AppToast.show(context, R.string.error_occurred_try_again)
                },
                onCompleted = ::leave,
            ) { }
    }

    private fun leave() {
        leaving = true
        appActivity?.onBackPressed()
    }

    /** RN's `handleBack`: unsaved edits ask "Save changes?"; Yes saves and leaves, Don't Save drops them. */
    private fun handleBackPress(): Boolean {
        if (leaving || saving || draft == null || draft == original) return false
        WidgetNoticeDialog.show(
            fragmentManager = parentFragmentManager,
            headerText = getString(R.string.roles_settings_unsaved_title),
            bodyText = getString(R.string.roles_settings_unsaved_body),
            okText = getString(R.string.yes_text),
            cancelText = getString(R.string.roles_settings_dont_save),
            listenerMap = mapOf(
                R.id.notice_ok to { _: View -> save() },
                R.id.CANCEL_BUTTON to { _: View -> leave() },
            ),
        )
        return true
    }

    /** The Display section's editable fields, as RN's `GuildSettingsRolesStore` holds them. */
    data class Draft(
        val name: String,
        val color: Int,
        val colors: GuildRoleColors?,
        val hoist: Boolean,
        val mentionable: Boolean,
    ) {
        /** One picked colour makes a solid role; two or three keep it a gradient. 0 is "no colour". */
        fun withColors(picked: List<Int>): Draft = when {
            picked.isEmpty() -> this
            picked.size == 1 || picked.drop(1).all { it == 0 } -> copy(color = picked[0], colors = null)
            else -> copy(color = picked[0], colors = GuildRoleColors(picked[0], picked[1], picked.getOrNull(2)))
        }

        /**
         * RN's Display save body: name, both colour fields and the two switches. A solid colour
         * still sends `colors`, with only the primary set. [id] rides along as 126.21's role PATCH did.
         */
        fun body(id: Long) = RestAPIParams.Role(
            id = id,
            name = name,
            color = color,
            colors = colors ?: GuildRoleColors(color, null, null),
            hoist = hoist,
            mentionable = mentionable,
        )

        fun swatchColors(): List<Int> = colors?.takeIf { it.secondaryColor != null }
            ?.let { listOfNotNull(it.primaryColor, it.secondaryColor, it.tertiaryColor) }
            ?.map { OPAQUE or it }
            ?: listOf(if (color == 0) DEFAULT_ROLE_COLOR else OPAQUE or color)

        companion object {
            fun of(role: GuildRole) = Draft(role.name, role.color, role.colors, role.hoist, role.mentionable)
        }
    }

    data class Model(
        val role: GuildRole,
        /** RN's `locked`: the role is not below the user's highest (the owner is never locked). */
        val locked: Boolean,
        val canUseRoleIcons: Boolean,
    ) {
        companion object {
            fun observe(guildId: Long, roleId: Long): Observable<Model?> = StoreStream.getUsers().observeMe().flatMap { me ->
                Observable.combineLatest(
                    StoreStream.getGuilds().observeGuild(guildId),
                    StoreStream.getGuilds().observeComputed(guildId).map { it[me.id] },
                    StoreStream.getGuilds().observeRoles(guildId),
                ) { guild, member, roles -> create(me.id, guild, member, roles, roleId) }
            }.distinctUntilChanged()

            internal fun create(meId: Long, guild: Guild?, member: GuildMember?, roles: Map<Long, GuildRole>, roleId: Long): Model? {
                val role = roles[roleId] ?: return null
                if (guild == null || member == null) return null
                val owner = guild.ownerId == meId
                return Model(
                    role = role,
                    locked = !owner && !RoleUtils.rankIsHigher(RoleUtils.getHighestRole(roles, member), role),
                    canUseRoleIcons = GuildFeature.ROLE_ICONS in guild.features,
                )
            }
        }
    }

    companion object {
        private const val EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val EXTRA_ROLE_ID = "INTENT_EXTRA_ROLE_ID"
        private const val DISABLED_ALPHA = 0.3f
        private const val SWATCH_RADIUS_DP = 3
        private const val OPAQUE = 0xFF000000.toInt()

        /** RN's `DEFAULT_ROLE_COLOR`, shown for a role without a colour. */
        private const val DEFAULT_ROLE_COLOR = 0xFF99AAB5.toInt()

        private fun hex(color: Int) = String.format("#%06X", color and 0xFFFFFF)

        fun launch(context: Context, guildId: Long, roleId: Long) = SettingsNavigation.launch(
            context,
            RolesSettingsEditRole::class.java,
            Intent().putExtra(EXTRA_GUILD_ID, guildId).putExtra(EXTRA_ROLE_ID, roleId),
        )
    }
}
