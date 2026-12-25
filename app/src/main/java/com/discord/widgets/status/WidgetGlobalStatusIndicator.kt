package com.discord.widgets.status

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.util.TypedValue
import android.view.View
import androidx.annotation.AttrRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.text.inSpans
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.vectordrawable.graphics.drawable.Animatable2Compat
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import com.discord.R
import com.discord.api.channel.getDisplayNameOrDefault
import com.discord.api.channel.isPrivate
import com.discord.app.AppFragment
import com.discord.app.appViewModels
import com.discord.databinding.WidgetGlobalStatusIndicatorBinding
import com.discord.i18n.i18nFormat
import com.discord.i18n.i18nPlural
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.color.setTint
import com.discord.utilities.drawable.getThemedDrawableRes
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.bindToComponentLifecycle
import com.discord.utilities.rx.ui
import com.discord.utilities.spans.TypefaceSpanCompat
import com.discord.widgets.voice.fullscreen.WidgetCallFullscreen
import com.discord.widgets.voice.sheet.WidgetVoiceBottomSheet
import java.util.concurrent.TimeUnit
import rx.Observable

/**
 * The app-wide status banner: a single strip above the app's content that reports the connection,
 * an ongoing call, or an invitation to speak on a stage.
 *
 * It is a fragment rather than a view because it outlives the screens beneath it — the banner has
 * to survive navigation between tabs while a call continues. Its own visibility is *not* decided
 * here; it comes from [WidgetGlobalStatusIndicatorState], which the fullscreen call screen also
 * writes to so the banner can suppress itself when it would only be repeating what that screen
 * already shows.
 */
class WidgetGlobalStatusIndicator : AppFragment(R.layout.widget_global_status_indicator) {

    private val viewModel: WidgetGlobalStatusIndicatorViewModel by appViewModels {
        WidgetGlobalStatusIndicatorViewModel()
    }

    private val indicatorState = WidgetGlobalStatusIndicatorState.Provider.get()
    private var lastIndicatorState: WidgetGlobalStatusIndicatorState.State? = null

    private var _binding: WidgetGlobalStatusIndicatorBinding? = null
    private val binding get() = requireNotNull(_binding)

    private var connectingVector: AnimatedVectorDrawableCompat? = null
    private var statusBarInset = 0
    private var baseTopPadding = 0
    private var baseBottomPadding = 0
    private var compactBanner = false

    /**
     * `AnimatedVectorDrawableCompat` plays once; restarting it on end is what makes the connecting
     * indicator loop.
     */
    private val connectingVectorReplayCallback = object : Animatable2Compat.AnimationCallback() {
        override fun onAnimationEnd(drawable: Drawable) {
            connectingVector?.start()
        }
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetGlobalStatusIndicatorBinding.bind(view)
        baseTopPadding = view.paddingTop
        baseBottomPadding = view.paddingBottom
        val topTypes = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
        statusBarInset = ViewCompat.getRootWindowInsets(view)?.getInsets(topTypes)?.top ?: 0
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            statusBarInset = insets.getInsets(topTypes).top
            applyIndicatorLayout()
            // Fullscreen call controls still need the bottom inset on Android 10 and earlier.
            insets
        }
        applyIndicatorLayout()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        indicatorState.observeState()
            .bindToComponentLifecycle(this)
            .appSubscribe(WidgetGlobalStatusIndicator::class.java) { configureUIVisibility(it) }

        viewModel.observeViewState()
            .bindDelay()
            .ui(this)
            .appSubscribe(WidgetGlobalStatusIndicator::class.java) { configureUI(it) }
    }

    override fun onDestroyView() {
        connectingVector?.unregisterAnimationCallback(connectingVectorReplayCallback)
        connectingVector?.stop()
        connectingVector = null
        ViewCompat.setOnApplyWindowInsetsListener(binding.root, null)
        _binding = null
        super.onDestroyView()
    }

    /**
     * Holds back the offline and connecting banners for the delay the store attached to them.
     *
     * A short network blip resolves before its delay elapses, and because this runs inside a
     * `switchMap` the pending emission is discarded when the next state arrives — so the user never
     * sees a banner for a hiccup that already fixed itself.
     */
    private fun Observable<WidgetGlobalStatusIndicatorViewModel.ViewState>.bindDelay() =
        switchMap { viewState ->
            val delay = when (viewState) {
                is WidgetGlobalStatusIndicatorViewModel.ViewState.Offline -> viewState.delay
                is WidgetGlobalStatusIndicatorViewModel.ViewState.Connecting -> viewState.delay
                else -> null
            }
            if (delay == null) {
                Observable.just(viewState)
            } else {
                Observable.just(viewState).delay(delay, TimeUnit.MILLISECONDS)
            }
        }

    private fun configureUIVisibility(state: WidgetGlobalStatusIndicatorState.State) {
        lastIndicatorState = state
        val show = state.isVisible && (!state.isViewingCall || binding.indicatorActions.visibility == View.VISIBLE)
        binding.root.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun configureUI(viewState: WidgetGlobalStatusIndicatorViewModel.ViewState) {
        compactBanner = viewState is WidgetGlobalStatusIndicatorViewModel.ViewState.Connecting ||
            viewState is WidgetGlobalStatusIndicatorViewModel.ViewState.Offline
        applyIndicatorLayout()
        binding.indicatorActions.visibility = View.GONE
        binding.alertText.visibility = View.GONE
        binding.root.setOnClickListener(null)
        binding.root.isClickable = false
        indicatorState.updateState(
            isVisible = viewState != WidgetGlobalStatusIndicatorViewModel.ViewState.Inactive,
            isCustomBackground = viewState.isSpeakingInOngoingCall,
        )

        connectingVector?.unregisterAnimationCallback(connectingVectorReplayCallback)
        connectingVector?.stop()

        when (viewState) {
            is WidgetGlobalStatusIndicatorViewModel.ViewState.Offline ->
                setupOfflineState(viewState.airplaneMode)
            is WidgetGlobalStatusIndicatorViewModel.ViewState.Connecting ->
                setupConnectingState()
            is WidgetGlobalStatusIndicatorViewModel.ViewState.CallOngoing -> {
                setupContainerClicks(viewState)
                setupIndicatorStatus(viewState)
            }
            is WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing -> {
                setupStageContainerClicks(viewState)
                setupStageIndicatorStatus(viewState)
            }
            WidgetGlobalStatusIndicatorViewModel.ViewState.Inactive -> Unit
        }
        // Stage actions can change without changing the shared visibility flags.
        lastIndicatorState?.let(::configureUIVisibility)
    }

    private fun applyIndicatorLayout() {
        // Both hosts already wrap their content. A hidden root occupies no space, and a
        // compact banner can grow past its minimum height at large font scales.
        binding.root.updatePadding(
            top = statusBarInset + if (compactBanner) 0 else baseTopPadding,
            bottom = if (compactBanner) 0 else baseBottomPadding,
        )
        val height = if (compactBanner) {
            statusBarInset + resources.getDimensionPixelSize(R.dimen.gateway_connecting_banner_height)
        } else 0
        if (binding.root.minimumHeight != height) binding.root.minimumHeight = height
    }

    // region connection states

    private fun setupOfflineState(airplaneMode: Boolean) {
        applyNeutralChrome()
        binding.indicatorText.setText(
            if (airplaneMode) R.string.network_offline_airplane_mode else R.string.network_offline,
        )
        binding.indicatorIcon.visibility = View.VISIBLE
        binding.indicatorIcon.setImageResource(
            requireContext().getThemedDrawableRes(
                if (airplaneMode) R.attr.ic_network_airplane_mode else R.attr.ic_network_offline,
            ),
        )
    }

    private fun setupConnectingState() {
        applyNeutralChrome()
        binding.indicatorText.text = getString(R.string.connecting)
        binding.indicatorIcon.visibility = View.VISIBLE

        // API 28 mis-renders this particular animated vector, so that one release gets the static
        // icon instead. The reference makes the same exception.
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
            binding.indicatorIcon.setImageResource(
                requireContext().getThemedDrawableRes(R.attr.ic_network_connecting),
            )
            return
        }
        if (connectingVector == null) {
            connectingVector = AnimatedVectorDrawableCompat.create(
                requireContext(),
                requireContext().getThemedDrawableRes(R.attr.ic_network_connecting_animated_vector),
            )
        }
        binding.indicatorIcon.setImageDrawable(
            connectingVector?.also {
                it.registerAnimationCallback(connectingVectorReplayCallback)
                it.start()
            },
        )
    }

    private fun applyNeutralChrome() {
        binding.root.setBackgroundColor(
            ColorCompat.getThemedColor(requireContext(), R.attr.colorBackgroundTertiary),
        )
        binding.indicatorText.setTextColor(
            ColorCompat.getThemedColor(requireContext(), R.attr.colorHeaderPrimary),
        )
    }

    // endregion

    // region ongoing call

    private fun setupContainerClicks(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.CallOngoing,
    ) {
        binding.root.setOnClickListener {
            if (viewState.selectedVoiceChannel.isPrivate()) {
                WidgetCallFullscreen.launch(requireContext(), viewState.selectedVoiceChannel.id)
            } else {
                WidgetVoiceBottomSheet.show(
                    parentFragmentManager,
                    viewState.selectedVoiceChannel.id,
                    forwardToFullscreenIfVideoActivated = true,
                    featureContext = WidgetVoiceBottomSheet.FeatureContext.HOME,
                )
            }
        }
    }

    private fun setupIndicatorStatus(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.CallOngoing,
    ) {
        binding.root.setBackgroundColor(
            ContextCompat.getColor(
                requireContext(),
                if (viewState.isRtcConnected) R.color.status_green_600 else R.color.status_red_500,
            ),
        )

        val channelName = viewState.selectedVoiceChannel
            .getDisplayNameOrDefault(requireContext(), includePrefix = false)
        val location = viewState.guild?.name?.let { "$it / $channelName" } ?: channelName
        binding.indicatorText.text = "${connectedText(viewState)}: $location"
        binding.indicatorText.setTextColor(ContextCompat.getColor(requireContext(), R.color.white))

        binding.indicatorIcon.visibility = View.VISIBLE
        binding.indicatorIcon.setImageResource(
            if (viewState.hasVideo) {
                R.drawable.ic_videocam_white_16dp
            } else {
                R.drawable.ic_call_indicator_voice_16dp
            },
        )
    }

    /**
     * The leading half of the banner text — what the connection is doing.
     *
     * The reference distinguishes six connection phases here (authenticating, awaiting endpoint,
     * no route, RTC connecting, connected, disconnected) and additionally reports "watching X's
     * stream". `RtcConnection` in this reconstruction exposes no phase beyond connected-or-not and
     * `StreamContextService` does not exist, so only the two end states are reachable. The four
     * intermediate strings are unused but present in `res/values/strings.xml` and drop in as soon
     * as the transport can report a phase.
     */
    private fun connectedText(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.CallOngoing,
    ): CharSequence = when {
        !viewState.isRtcConnected -> getString(R.string.connection_status_connecting)
        viewState.hasVideo -> getString(R.string.connection_status_video_connected)
        else -> getString(R.string.connection_status_voice_connected)
    }

    // endregion

    // region stage channel

    private fun setupStageContainerClicks(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing,
    ) {
        binding.root.setOnClickListener {
            WidgetCallFullscreen.launch(requireContext(), viewState.selectedVoiceChannel.id)
        }
        // Accepting means unmuting, so the microphone permission is requested first; declining
        // needs nothing.
        binding.indicatorAccept.setOnClickListener {
            requestMicrophone(
                onFailure = {
                    android.widget.Toast.makeText(
                        context,
                        R.string.stage_channel_permission_microphone_denied,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                },
                onSuccess = { viewModel.ackStageInvitationToSpeak(true) },
            )
        }
        binding.indicatorDecline.setOnClickListener { viewModel.ackStageInvitationToSpeak(false) }
    }

    private fun setupStageIndicatorStatus(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing,
    ) {
        val foreground = if (viewState.isSpeakingInOngoingCall) {
            ContextCompat.getColor(requireContext(), R.color.white)
        } else {
            ColorCompat.getThemedColor(requireContext(), R.attr.colorHeaderPrimary)
        }
        val background = if (viewState.isSpeakingInOngoingCall) {
            ContextCompat.getColor(requireContext(), R.color.status_green_600)
        } else {
            ColorCompat.getThemedColor(requireContext(), R.attr.colorBackgroundTertiary)
        }
        binding.root.setBackgroundColor(background)
        binding.indicatorText.setTextColor(foreground)
        binding.indicatorDecline.setTextColor(foreground)

        binding.indicatorActions.visibility = if (viewState.isInvitedToSpeak) View.VISIBLE else View.GONE
        // The icon is redundant on the call screen itself, which already shows one.
        binding.indicatorIcon.visibility =
            if (lastIndicatorState?.isViewingCall == false) View.VISIBLE else View.GONE
        binding.indicatorIcon.setImageDrawable(
            ContextCompat.getDrawable(requireContext(), R.drawable.ic_channel_stage_16dp)
                ?.also { it.setTint(foreground) },
        )

        if (viewState.isInvitedToSpeak) {
            setupSpeakInvitation(viewState)
        } else {
            binding.indicatorText.text = stageDescription(viewState)
        }
    }

    private fun setupSpeakInvitation(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing,
    ) {
        binding.indicatorText.setText(R.string.stage_speak_invite_header)
        binding.indicatorAccept.setText(R.string.stage_speak_invite_accept)
        binding.indicatorDecline.setText(R.string.stage_speak_invite_decline)
        binding.indicatorAccept.isEnabled = !viewState.isAckingInvitation
        binding.indicatorDecline.isEnabled = !viewState.isAckingInvitation

        binding.alertText.visibility = if (viewState.blockedUsersOnStage != 0) View.VISIBLE else View.GONE
        if (viewState.blockedUsersOnStage == 0) return
        val blockedUsers = requireContext().i18nPlural(
            R.plurals.stage_speak_invite_blocked_users_number,
            viewState.blockedUsersOnStage,
            "#" to viewState.blockedUsersOnStage,
        )
        binding.alertText.text = requireContext().i18nFormat(
            R.string.stage_speak_invite_blocked_users,
            "number" to blockedUsers,
        )
    }

    /** "Topic: Guild: Channel", with the topic weighted more heavily than its context. */
    private fun stageDescription(
        viewState: WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing,
    ): CharSequence {
        val context = requireContext()
        return SpannableStringBuilder().apply {
            viewState.stageInstance?.topic?.let {
                appendWithFont(context, R.attr.font_primary_semibold, it)
                appendWithFont(context, R.attr.font_primary_semibold, ": ")
            }
            viewState.guild?.name?.let {
                appendWithFont(context, R.attr.font_primary_normal, it)
                appendWithFont(context, R.attr.font_primary_normal, ": ")
            }
            appendWithFont(
                context,
                R.attr.font_primary_normal,
                viewState.selectedVoiceChannel.getDisplayNameOrDefault(context, includePrefix = false),
            )
        }
    }

    /**
     * Reference: `SpannableUtilsKt.appendWithFont`, which is not reconstructed. Move this there
     * when it lands — it is generally useful and this is its second-most-likely caller.
     */
    private fun SpannableStringBuilder.appendWithFont(
        context: Context,
        @AttrRes fontAttr: Int,
        text: CharSequence,
    ) {
        val typeface = context.themedTypeface(fontAttr)
        if (typeface == null) append(text) else inSpans(TypefaceSpanCompat(typeface)) { append(text) }
    }

    private fun Context.themedTypeface(@AttrRes fontAttr: Int): Typeface? {
        val resolved = TypedValue()
        if (!theme.resolveAttribute(fontAttr, resolved, true) || resolved.resourceId == 0) return null
        return runCatching { ResourcesCompat.getFont(this, resolved.resourceId) }.getOrNull()
    }

    // endregion

}
