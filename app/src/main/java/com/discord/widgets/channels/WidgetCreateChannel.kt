package com.discord.widgets.channels

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.channel.Channel
import com.discord.api.channel.getDisplayName
import com.discord.api.guild.GuildFeature
import com.discord.api.permission.Permission
import com.discord.api.permission.PermissionOverwrite
import com.discord.api.role.GuildRole
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.databinding.WidgetCreateChannelBinding
import com.discord.databinding.WidgetCreateChannelModernBinding
import com.discord.i18n.setI18nText
import com.discord.models.guild.Guild
import com.discord.models.member.GuildMember
import com.discord.models.user.MeUser
import com.discord.models.user.User
import com.discord.restapi.RestAPIParams
import com.discord.stores.StoreStream
import com.discord.utilities.channel.ChannelSelector
import com.discord.utilities.channel.guildChannelIcon
import com.discord.utilities.error.RestApiError
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.guilds.RoleUtils
import com.discord.utilities.mg_recycler.MGRecyclerAdapter
import com.discord.utilities.permissions.PermissionUtils
import com.discord.utilities.rest.RestAPI
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.computationLatest
import com.discord.utilities.rx.restSubscribeOn
import com.discord.utilities.rx.ui
import com.discord.utilities.view.extensions.getTextOrEmpty
import com.discord.views.CheckedSetting
import com.discord.views.RadioManager
import com.discord.widgets.channels.permissions.AddMemberAdapter
import com.discord.widgets.channels.permissions.PermissionOwner
import com.discord.widgets.channels.permissions.WidgetCreateChannelAddMember
import rx.Observable
import rx.functions.Func5

/**
 * Creates a channel or category. The modern layout follows React Native's `CreateChannelModal`:
 * the type rows and their gating, name sanitizing as you type, and a private channel's
 * "Add members or roles" step before the request. The legacy UI keeps 126.21's inline role list.
 */
class WidgetCreateChannel : AppFragment() {
    private val guildId get() = extraLong(INTENT_GUILD_ID, -1L)
    private val initialType get() = extraInt(INTENT_TYPE, Channel.GUILD_TEXT)
    private val categoryId get() = extraLongOrNull(INTENT_CATEGORY_ID)
    private val provideResultOnly get() = extraBoolean(INTENT_PROVIDE_RESULT_ONLY)
    private val shouldDefaultPrivate get() = extraBoolean(INTENT_SHOULD_CHANNEL_DEFAULT_PRIVATE)
    private val disablePrivateSwitch get() = extraBoolean(INTENT_DISABLE_PRIVATE_SWITCH)
    private val disableAnnouncementType get() = extraBoolean(INTENT_DISABLE_ANNOUNCEMENT_CHANNEL_TYPE)
    private val forcedPrivate get() = disablePrivateSwitch && shouldDefaultPrivate

    private val modern by lazy { !FeatureFlags.legacyUiEnabled() }
    private var _binding: WidgetCreateChannelBinding? = null
    private val binding get() = requireNotNull(_binding)

    /** The modern-only views; null in the legacy UI. */
    private var modernBinding: WidgetCreateChannelModernBinding? = null
    private lateinit var rolesAdapter: RolesAdapter
    private var membersAdapter: AddMemberAdapter? = null
    private var model: Model? = null
    private var members = MembersState()

    private var channelType = Channel.GUILD_TEXT
    private val typeRadios = LinkedHashMap<Int, android.widget.RadioButton>()
    private var radioManager: RadioManager? = null

    /** The roles and members picked on the modern "Add members or roles" step, in pick order. */
    private val picks = LinkedHashMap<Long, PermissionOverwrite.Type>()
    private var memberQuery = ""
    private var sanitizing = false

    /** Set while the create request is in flight, so a second tap cannot create a duplicate. */
    private var creating = false

    private val membersPageBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showMembersPage(false)
    }

    private val isPrivate: Boolean
        get() = forcedPrivate ||
            (binding.createChannelPrivateSwitch.isChecked && channelType != Channel.GUILD_STAGE_VOICE)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(if (modern) R.layout.widget_create_channel_modern else R.layout.widget_create_channel, container, false)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = WidgetCreateChannelBinding.bind(view).also { _binding = it }
        val modernBinding = if (modern) WidgetCreateChannelModernBinding.bind(view).also { modernBinding = it } else null
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, membersPageBack)
        channelType = if (initialType == Channel.CATEGORY) Channel.CATEGORY else initialType

        rolesAdapter = RolesAdapter()
        binding.createChannelRoleAccessRecycler.layoutManager = LinearLayoutManager(view.context)
        binding.createChannelRoleAccessRecycler.adapter = rolesAdapter
        binding.createChannelRoleAccessRecycler.isNestedScrollingEnabled = false
        binding.createChannelPrivateSwitch.isChecked = shouldDefaultPrivate || disablePrivateSwitch

        typeRadios[Channel.GUILD_TEXT] = binding.createChannelTextRadio
        typeRadios[Channel.GUILD_VOICE] = binding.createChannelVoiceRadio
        typeRadios[Channel.GUILD_ANNOUNCEMENT] = binding.createChannelAnnouncementsRadio
        typeRadios[Channel.GUILD_STAGE_VOICE] = binding.createChannelStageRadio
        typeRadios[Channel.GUILD_FORUM] = binding.createChannelForumRadio
        modernBinding?.let { typeRadios[Channel.GUILD_MEDIA] = it.createChannelMediaRadio }
        radioManager = RadioManager(typeRadios.values.toList())
        typeContainers().forEach { (type, container) ->
            container.setOnClickListener { if (channelType != type) onTypeSelected(type) }
        }
        typeRadios[channelType]?.let { radioManager?.setChecked(it) }

        binding.createChannelPrivateContainer.setOnClickListener {
            binding.createChannelPrivateSwitch.isChecked = !binding.createChannelPrivateSwitch.isChecked
            configureForm()
        }

        val nameInput = binding.createChannelNameLayout.editText
        nameInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                if (!sanitizing) normalizeName()
                modernBinding?.createChannelError?.isVisible = false
                configureMenu()
            }
        })

        modernBinding?.let { mb ->
            val adapter = MGRecyclerAdapter.configure(AddMemberAdapter(mb.createChannelMembersRecycler))
            adapter.setOnClickListener { id, type ->
                if (picks.remove(id) == null) picks[id] = type
                configureMembers()
            }
            membersAdapter = adapter
            mb.createChannelMembersSearch.bindTextWatcher(this) { query ->
                memberQuery = query
                configureMembers()
                if (query.isNotBlank()) StoreStream.getGatewayConnection().requestGuildMembers(guildId, query.trim())
            }
        }
        configureForm()
    }

    override fun onDestroyView() {
        _binding = null
        modernBinding = null
        membersAdapter = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        Model.observe(guildId, categoryId).ui(this)
            .appSubscribe(WidgetCreateChannel::class.java) { configureUI(it) }
        if (modern) {
            Observable.combineLatest(
                StoreStream.getGuilds().observeComputed(guildId),
                StoreStream.getUsers().observeAllUsers(),
            ) { members, users -> MembersState(members, users) }
                .computationLatest().ui(this)
                .appSubscribe(WidgetCreateChannel::class.java) {
                    members = it
                    configureMembers()
                }
        }
    }

    private fun typeContainers(): Map<Int, View> = buildMap {
        put(Channel.GUILD_TEXT, binding.createChannelTextContainer)
        put(Channel.GUILD_VOICE, binding.createChannelVoiceContainer)
        put(Channel.GUILD_ANNOUNCEMENT, binding.createChannelAnnouncementsContainer)
        put(Channel.GUILD_STAGE_VOICE, binding.createChannelStageContainer)
        put(Channel.GUILD_FORUM, binding.createChannelForumContainer)
        modernBinding?.let { put(Channel.GUILD_MEDIA, it.createChannelMediaContainer) }
    }

    private fun onTypeSelected(type: Int) {
        channelType = type
        typeRadios[type]?.let { radioManager?.setChecked(it) }
        normalizeName()
        configureForm()
    }

    /** RN `updateName`: a text-like channel's name is sanitized as it is typed, and again on a type change. */
    private fun normalizeName() {
        val input = binding.createChannelNameLayout.editText ?: return
        val current = input.text.toString()
        val normalized = CreateChannelRules.normalizeName(current, channelType)
        if (normalized == current) return
        val cursor = (input.selectionEnd - (current.length - normalized.length)).coerceIn(0, normalized.length)
        sanitizing = true
        input.setText(normalized)
        input.setSelection(cursor)
        sanitizing = false
    }

    private fun configureUI(state: Model?) {
        _binding ?: return
        if (state?.canCreate != true) {
            activity?.finish()
            return
        }
        model = state
        rolesAdapter.submit(state.roles)
        val availableTypes = CreateChannelRules.channelTypes(
            state.features,
            state.canCreateStage,
            isPrivate = false,
            announcementAllowed = !disableAnnouncementType,
        )
        if (channelType != Channel.CATEGORY && channelType !in availableTypes) onTypeSelected(Channel.GUILD_TEXT)
        configureForm()
        configureMembers()
    }

    private fun configureForm() {
        val binding = _binding ?: return
        val state = model
        val isCategory = channelType == Channel.CATEGORY
        val modernBinding = modernBinding

        if (!isMembersPageShown()) {
            setActionBarDisplayHomeAsUpEnabled()
            setActionBarTitle(if (isCategory) R.string.create_category else R.string.create_channel)
        }

        binding.createChannelTypeContainer.isVisible = !isCategory
        if (state != null) {
            val shown = CreateChannelRules.channelTypes(
                state.features,
                if (modern) state.canCreateStage else state.canCreateCommunityChannels && state.canManageRoles,
                isPrivate = modern && isPrivate,
                announcementAllowed = !disableAnnouncementType,
            )
            typeContainers().forEach { (type, container) ->
                container.isVisible = type in shown
                container.isSelected = type == channelType
            }
            modernBinding?.createChannelTypeGroup?.refresh()
        }

        val privateAvailable = channelType != Channel.GUILD_STAGE_VOICE && !disablePrivateSwitch
        binding.createChannelPrivateContainer.isVisible = privateAvailable
        binding.createChannelPrivateInfo.isVisible = privateAvailable

        if (modernBinding == null) {
            binding.createChannelNameLayout.hint =
                getString(if (isCategory) R.string.category_name else R.string.form_label_channel_name)
            binding.createChannelRoleDivider.isVisible = privateAvailable
            binding.createChannelRoleHeader.isVisible = privateAvailable && binding.createChannelPrivateSwitch.isChecked
            binding.createChannelRoleAccessRecycler.isVisible = privateAvailable && binding.createChannelPrivateSwitch.isChecked
        } else {
            configureModernForm(modernBinding, state, isCategory, privateAvailable)
        }
        configureMenu()
    }

    private fun configureModernForm(
        mb: WidgetCreateChannelModernBinding,
        state: Model?,
        isCategory: Boolean,
        privateAvailable: Boolean,
    ) {
        mb.createChannelNameLabel.setText(if (isCategory) R.string.category_name else R.string.form_label_channel_name)
        mb.createChannelNameInput.setHint(
            when (channelType) {
                Channel.CATEGORY -> R.string.category_name_placeholder
                Channel.GUILD_FORUM -> R.string.forum_channel_name_placeholder
                else -> R.string.channel_name_placeholder
            },
        )
        mb.createChannelNameNote.isVisible = channelType == Channel.GUILD_FORUM

        // RN swaps each type's icon for its locked variant while the channel is private; media has none.
        val locked = isPrivate
        binding.createChannelTextIcon.setImageResource(if (locked) R.drawable.ic_channel_text_locked else R.drawable.ic_channel_text)
        binding.createChannelVoiceIcon.setImageResource(
            if (locked) R.drawable.ic_channel_voice_locked else R.drawable.ic_channel_voice_grey_header_24dp,
        )
        binding.createChannelForumIcon.setImageResource(if (locked) R.drawable.ic_channel_forum_locked else R.drawable.ic_discord_forum_filled)
        binding.createChannelAnnouncementsIcon.setImageResource(
            if (locked) R.drawable.ic_channel_announcements_locked else R.drawable.ic_channel_announcements,
        )
        binding.createChannelStageIcon.setImageResource(if (locked) R.drawable.ic_channel_stage_locked else R.drawable.ic_channel_stage_24dp)

        binding.createChannelPrivateTitle.setText(if (isCategory) R.string.private_category else R.string.private_channel)
        binding.createChannelPrivateInfo.setText(
            when {
                isCategory -> R.string.channel_permissions_private_category_description
                channelType == Channel.GUILD_VOICE -> R.string.channel_permissions_private_channel_description_voice
                else -> R.string.channel_permissions_private_channel_description
            },
        )
        mb.createChannelPrivateGroup.refresh()

        val hint = CreateChannelRules.privateHint(channelType)
        val showHint = privateAvailable && isPrivate && state != null && hint != null &&
            !CreateChannelRules.canCreatePrivate(channelType, state.canView, state.canConnect)
        mb.createChannelPrivateError.isVisible = showHint
        if (showHint && hint != null) mb.createChannelPrivateError.setI18nText(hint)
    }

    private fun canSubmit(): Boolean {
        val state = model ?: return false
        if (creating || binding.createChannelNameLayout.getTextOrEmpty().isEmpty()) return false
        return !isPrivate || !modern || CreateChannelRules.canCreatePrivate(channelType, state.canView, state.canConnect)
    }

    /** RN's header button: Next before the members or stage moderators step, Skip on an empty pick, else Create. */
    private fun configureMenu() {
        _binding ?: return
        val label = when {
            !modern -> R.string.create
            isMembersPageShown() -> if (picks.isEmpty()) R.string.skip else R.string.create
            isPrivate || (channelType == Channel.GUILD_STAGE_VOICE && model?.canManageRoles == true) -> R.string.next
            else -> R.string.create
        }
        setActionBarOptionsMenu(R.menu.menu_channel_create, onSelected = {
            if (it.itemId == R.id.menu_sort_channel) onSubmit()
        }) { menu ->
            menu.findItem(R.id.menu_sort_channel)?.apply {
                if (modern) {
                    icon = null
                    setTitle(label)
                }
                isEnabled = canSubmit()
            }
        }
    }

    private fun onSubmit() {
        if (!canSubmit()) return
        if (modern && isPrivate && !isMembersPageShown()) {
            showMembersPage(true)
            return
        }
        createChannel()
    }

    private fun isMembersPageShown() = modernBinding?.createChannelMembers?.isVisible == true

    private fun showMembersPage(show: Boolean) {
        val mb = modernBinding ?: return
        mb.createChannelForm.isVisible = !show
        mb.createChannelMembers.isVisible = show
        membersPageBack.isEnabled = show
        hideKeyboard()
        if (show) {
            setActionBarTitle(R.string.channel_permissions_add_members_title)
            configureMembers()
        }
        configureForm()
    }

    private fun configureMembers() {
        val adapter = membersAdapter ?: return
        val state = model ?: return
        adapter.setData(memberItems(state.guild, state.roles, members, memberQuery, picks))
        configureMenu()
    }

    private fun createChannel() {
        val state = model ?: return
        creating = true
        configureMenu()
        val type = channelType
        val roleIds = if (modern) {
            picks.filterValues { it == PermissionOverwrite.Type.ROLE }.keys
        } else {
            rolesAdapter.selectedRoleIds
        }
        val memberIds = picks.filterValues { it == PermissionOverwrite.Type.MEMBER }.keys
        RestAPI.api.createGuildChannel(
            guildId,
            RestAPIParams.CreateGuildChannel(
                type = type,
                id = null,
                name = binding.createChannelNameLayout.getTextOrEmpty(),
                parentId = categoryId,
                permissionOverwrites = CreateChannelRules.permissionOverwrites(
                    guildId,
                    type,
                    isPrivate,
                    roleIds,
                    memberIds,
                    state.meId.takeUnless { state.isOwner || state.isAdmin },
                ),
                topic = null,
            ),
        ).restSubscribeOn(retry = false).map { it.body() }.filter { it != null }.map { it!! }
            .ui(this)
            .appSubscribe(
                javaClass,
                if (modern) null else requireContext(),
                errorHandler = ::onCreateFailed,
                onTerminated = {
                    creating = false
                    configureMenu()
                },
            ) { onChannelCreated(it, state) }
    }

    /** RN shows the name error, else the request's message, under the form. */
    private fun onCreateFailed(error: RestApiError) {
        val mb = modernBinding ?: return
        val context = context ?: return
        showMembersPage(false)
        mb.createChannelError.text = error.messages["name"]?.firstOrNull() ?: error.displayString(context)
        mb.createChannelError.isVisible = true
    }

    private fun onChannelCreated(channel: Channel, state: Model) {
        if (provideResultOnly) {
            requireActivity().setResult(
                Activity.RESULT_OK,
                Intent()
                    .putExtra(RESULT_EXTRA_CHANNEL_ID, channel.id)
                    .putExtra(RESULT_EXTRA_CHANNEL_NAME, channel.getDisplayName())
                    .putExtra(RESULT_EXTRA_CHANNEL_ICON_RES_ID, guildChannelIcon(channel)),
            )
        } else {
            if (CreateChannelRules.opensAfterCreate(channel.type)) ChannelSelector.getInstance().selectChannel(channel)
            if (channel.type == Channel.GUILD_STAGE_VOICE && state.canManageRoles) {
                WidgetCreateChannelAddMember.create(requireContext(), channel.id)
            }
        }
        hideKeyboard()
        activity?.finish()
    }

    private fun extraLong(key: String, default: Long) =
        arguments?.takeIf { it.containsKey(key) }?.getLong(key) ?: mostRecentIntent.getLongExtra(key, default)

    private fun extraLongOrNull(key: String): Long? =
        arguments?.takeIf { it.containsKey(key) }?.getLong(key)
            ?: mostRecentIntent.takeIf { it.hasExtra(key) }?.getLongExtra(key, 0L)

    private fun extraInt(key: String, default: Int) =
        arguments?.takeIf { it.containsKey(key) }?.getInt(key) ?: mostRecentIntent.getIntExtra(key, default)

    private fun extraBoolean(key: String) =
        arguments?.takeIf { it.containsKey(key) }?.getBoolean(key) ?: mostRecentIntent.getBooleanExtra(key, false)

    private data class MembersState(
        val members: Map<Long, GuildMember> = emptyMap(),
        val users: Map<Long, User> = emptyMap(),
    )

    internal data class Model(
        val guild: Guild,
        val meId: Long,
        val isOwner: Boolean,
        val isAdmin: Boolean,
        val canCreate: Boolean,
        val canManageRoles: Boolean,
        val canCreateCommunityChannels: Boolean,
        val canCreateStage: Boolean,
        val canView: Boolean,
        val canConnect: Boolean,
        val roles: List<GuildRole>,
    ) {
        val features: Set<GuildFeature> get() = guild.features

        companion object {
            fun observe(guildId: Long, categoryId: Long?): Observable<Model?> {
                val stores = StoreStream
                return Observable.combineLatest(
                    stores.getUsers().observeMe(),
                    stores.getGuilds().observeGuild(guildId),
                    stores.getPermissions().observePermissionsForGuild(guildId),
                    stores.getPermissions().observePermissionsForChannel(categoryId ?: 0L),
                    stores.getGuilds().observeSortedRoles(guildId),
                    Func5<MeUser, Guild?, Long?, Long?, List<GuildRole>, Model?> {
                            me, guild, guildPermissions, categoryPermissions, roles ->
                        create(me, guild, guildPermissions, categoryPermissions, roles)
                    },
                ).computationLatest().distinctUntilChanged()
            }

            internal fun create(
                me: MeUser,
                guild: Guild?,
                guildPermissions: Long?,
                categoryPermissions: Long?,
                roles: List<GuildRole>,
            ): Model? {
                guild ?: return null
                val effectivePermissions = categoryPermissions ?: guildPermissions
                val isOwner = guild.isOwner(me.id)
                return Model(
                    guild = guild,
                    meId = me.id,
                    isOwner = isOwner,
                    isAdmin = PermissionUtils.can(Permission.ADMINISTRATOR, guildPermissions),
                    canCreate = PermissionUtils.canAndIsElevated(
                        Permission.MANAGE_CHANNELS,
                        effectivePermissions,
                        me.mfaEnabled,
                        guild.mfaLevel,
                    ),
                    canManageRoles = PermissionUtils.canAndIsElevated(
                        Permission.MANAGE_ROLES,
                        effectivePermissions,
                        me.mfaEnabled,
                        guild.mfaLevel,
                    ),
                    canCreateCommunityChannels = GuildFeature.COMMUNITY in guild.features,
                    canCreateStage = CreateChannelRules.canCreateStage(guild.features, isOwner, guildPermissions),
                    canView = PermissionUtils.can(Permission.VIEW_CHANNEL, guildPermissions),
                    canConnect = PermissionUtils.can(Permission.CONNECT, guildPermissions),
                    roles = roles.filterNot { it.id == guild.id },
                )
            }
        }
    }

    private class RolesAdapter : RecyclerView.Adapter<RolesAdapter.Holder>() {
        private var roles = emptyList<GuildRole>()
        val selectedRoleIds = linkedSetOf<Long>()

        /** Keeps the user's picks across store re-emissions; only roles that vanished are dropped. */
        fun submit(value: List<GuildRole>) {
            roles = value
            selectedRoleIds.retainAll(value.mapTo(HashSet(), GuildRole::id))
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.view_checkable_role_list_item_themed, parent, false) as CheckedSetting,
        )

        override fun getItemCount() = roles.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val role = roles[position]
            holder.setting.setText(role.name)
            holder.setting.setTextColor(RoleUtils.getRoleColor(role, holder.setting.context))
            holder.setting.setChecked(role.id in selectedRoleIds)
            holder.setting.setContainerClickListener {
                if (!selectedRoleIds.add(role.id)) selectedRoleIds.remove(role.id)
                notifyItemChanged(position)
            }
        }

        class Holder(val setting: CheckedSetting) : RecyclerView.ViewHolder(setting)
    }

    companion object {
        private const val INTENT_CATEGORY_ID = "INTENT_CATEGORY_ID"
        private const val INTENT_DISABLE_ANNOUNCEMENT_CHANNEL_TYPE = "INTENT_DISABLE_ANNOUNCEMENT_CHANNEL_TYPE"
        private const val INTENT_DISABLE_PRIVATE_SWITCH = "INTENT_DISABLE_PRIVATE_SWITCH"
        private const val INTENT_GUILD_ID = "INTENT_GUILD_ID"
        private const val INTENT_PROVIDE_RESULT_ONLY = "INTENT_PROVIDE_RESULT_ONLY"
        private const val INTENT_SHOULD_CHANNEL_DEFAULT_PRIVATE = "INTENT_SHOULD_CHANNEL_DEFAULT_PRIVATE"
        private const val INTENT_TYPE = "INTENT_TYPE"
        private const val RESULT_EXTRA_CHANNEL_ICON_RES_ID = "RESULT_EXTRA_CHANNEL_ICON_RES_ID"
        private const val RESULT_EXTRA_CHANNEL_ID = "RESULT_EXTRA_CHANNEL_ID"
        private const val RESULT_EXTRA_CHANNEL_NAME = "RESULT_EXTRA_CHANNEL_NAME"

        @JvmStatic
        @JvmOverloads
        fun show(context: Context, guildId: Long, type: Int = Channel.GUILD_TEXT, categoryId: Long? = null) =
            AppScreenRouter.launch(context, WidgetCreateChannel::class.java, extras(guildId, type, categoryId))

        @JvmStatic
        @JvmOverloads
        fun launch(
            context: Context,
            launcher: ActivityResultLauncher<Intent>,
            guildId: Long,
            type: Int = Channel.GUILD_TEXT,
            categoryId: Long? = null,
            shouldChannelDefaultPrivate: Boolean = false,
            provideResultOnly: Boolean = false,
            disablePrivateSwitch: Boolean = false,
            disableAnnouncementChannelType: Boolean = false,
        ) = AppScreenRouter.launchForResult(
            context,
            launcher,
            WidgetCreateChannel::class.java,
            extras(guildId, type, categoryId)
                .putExtra(INTENT_SHOULD_CHANNEL_DEFAULT_PRIVATE, shouldChannelDefaultPrivate)
                .putExtra(INTENT_PROVIDE_RESULT_ONLY, provideResultOnly)
                .putExtra(INTENT_DISABLE_PRIVATE_SWITCH, disablePrivateSwitch)
                .putExtra(INTENT_DISABLE_ANNOUNCEMENT_CHANNEL_TYPE, disableAnnouncementChannelType),
        )

        @JvmStatic
        fun registerForResult(
            fragment: AppFragment,
            callback: (Long, String, Int) -> Unit,
        ): ActivityResultLauncher<Intent> = fragment.registerForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val data = result.data ?: return@registerForActivityResult
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val id = data.getLongExtra(RESULT_EXTRA_CHANNEL_ID, -1L)
            val name = data.getStringExtra(RESULT_EXTRA_CHANNEL_NAME)
            val icon = data.getIntExtra(RESULT_EXTRA_CHANNEL_ICON_RES_ID, -1)
            if (id != -1L && !name.isNullOrBlank() && icon != -1) callback(id, name, icon)
        }

        /**
         * RN `AddMembersBody` rows: roles (no @everyone; administrators already see everything) then
         * members (not the owner), filtered by [query] and checked by [picks].
         */
        private fun memberItems(
            guild: Guild,
            roles: List<GuildRole>,
            state: MembersState,
            query: String,
            picks: Map<Long, PermissionOverwrite.Type>,
        ): List<AddMemberAdapter.Item> {
            val needle = query.trim()
            val roleRows = roles
                .filter { (it.permissions and Permission.ADMINISTRATOR) == 0L && it.name.contains(needle, true) }
                .map {
                    AddMemberAdapter.Item.PermissionOwnerItem(
                        PermissionOwner.Role(it),
                        picks[it.id] == PermissionOverwrite.Type.ROLE,
                        AddMemberAdapter.Item.AddStatus.CanAdd,
                    )
                }
            val memberRows = state.members.keys.asSequence()
                .filter { it != guild.ownerId }
                .mapNotNull { state.users[it] }
                .filter { user ->
                    user.username.contains(needle, true) || state.members[user.id]?.nick?.contains(needle, true) == true
                }
                .sortedBy { (state.members[it.id]?.nick ?: it.username).lowercase() }
                .map { user ->
                    AddMemberAdapter.Item.PermissionOwnerItem(
                        PermissionOwner.Member(user, state.members[user.id]?.nick, false),
                        picks[user.id] == PermissionOverwrite.Type.MEMBER,
                        AddMemberAdapter.Item.AddStatus.CanAdd,
                    )
                }.toList()
            return buildList {
                if (roleRows.isNotEmpty()) {
                    add(AddMemberAdapter.Item.CategoryItem(AddMemberAdapter.Item.CategoryType.ROLE))
                    addAll(roleRows)
                }
                if (memberRows.isNotEmpty()) {
                    add(AddMemberAdapter.Item.CategoryItem(AddMemberAdapter.Item.CategoryType.MEMBER))
                    addAll(memberRows)
                }
            }
        }

        private fun extras(guildId: Long, type: Int, categoryId: Long?) = Intent()
            .putExtra(INTENT_GUILD_ID, guildId)
            .putExtra(INTENT_TYPE, type)
            .apply { categoryId?.let { putExtra(INTENT_CATEGORY_ID, it) } }
    }
}
