package com.discord.widgets.servers.member_verification

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentManager
import com.discord.R
import com.discord.app.AppDialog
import com.discord.app.AppToast
import com.discord.app.appViewModels
import com.discord.databinding.WidgetMemberVerificationPendingDialogBinding
import com.discord.stores.StoreNotices
import com.discord.stores.StoreStream
import com.discord.utilities.color.ColorCompat
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import com.discord.utilities.uri.UriHandler
import com.discord.widgets.home.WidgetHome

class MemberVerificationPendingDialog : AppDialog(R.layout.widget_member_verification_pending_dialog) {

    private val guildId: Long get() = argumentsOrDefault.getLong(INTENT_EXTRA_GUILD_ID)
    private val requestedState: MemberVerificationPendingViewModel.DialogState?
        get() = argumentsOrDefault.getSerializable(INTENT_EXTRA_DIALOG_STATE)
            as? MemberVerificationPendingViewModel.DialogState
    private val viewModel: MemberVerificationPendingViewModel by appViewModels {
        MemberVerificationPendingViewModel(guildId, requestedState)
    }

    private var _binding: WidgetMemberVerificationPendingDialogBinding? = null
    private val binding get() = checkNotNull(_binding)

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        _binding = WidgetMemberVerificationPendingDialogBinding.bind(view)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState().distinctUntilChanged().ui(this)
            .appSubscribe(MemberVerificationPendingDialog::class.java, context) { state ->
                when (state) {
                    is MemberVerificationPendingViewModel.ViewState.Loaded -> configure(state)
                    is MemberVerificationPendingViewModel.ViewState.Completed -> {
                        if (state.reapply) WidgetMemberVerification.create(requireContext(), guildId, "Membership Gating")
                        dismiss()
                    }
                }
            }
        viewModel.observeEvents().ui(this)
            .appSubscribe(MemberVerificationPendingDialog::class.java, context) { event ->
                if (event is MemberVerificationPendingViewModel.Event.Error) {
                    AppToast.show(this, R.string.guild_settings_public_update_failed)
                }
            }
    }

    private fun configure(state: MemberVerificationPendingViewModel.ViewState.Loaded) {
        isCancelable = !state.submitting
        binding.memberVerificationPrimaryBtn.isEnabled = !state.submitting
        binding.memberVerificationSecondaryBtn.isEnabled = !state.submitting
        binding.memberVerificationTertiaryBtn.isEnabled = !state.submitting
        binding.memberVerificationPendingImg.visibility = if (state.showPendingImage) View.VISIBLE else View.GONE
        binding.memberVerificationTertiaryBtn.visibility = if (state.showTertiaryButton) View.VISIBLE else View.GONE
        binding.memberVerificationSecondaryBtn.visibility = View.VISIBLE
        binding.memberVerificationPrimaryBtn.backgroundTintList = ColorStateList.valueOf(
            if (state.dialogState in setOf(
                    MemberVerificationPendingViewModel.DialogState.CANCEL,
                    MemberVerificationPendingViewModel.DialogState.LEAVE,
                )
            ) {
                ContextCompat.getColor(requireContext(), R.color.status_red_500)
            } else {
                ColorCompat.getThemedColor(requireContext(), R.attr.color_brand_500)
            },
        )
        when (state.dialogState) {
            MemberVerificationPendingViewModel.DialogState.UPGRADE -> configureUpgrade()
            MemberVerificationPendingViewModel.DialogState.PENDING -> configurePending(state)
            MemberVerificationPendingViewModel.DialogState.CANCEL -> configureCancel()
            MemberVerificationPendingViewModel.DialogState.REJECTED -> configureRejected(state.rejectionReason)
            MemberVerificationPendingViewModel.DialogState.LEAVE -> configureLeave()
        }
    }

    private fun configureUpgrade() {
        binding.memberVerificationPendingImg.setImageResource(R.drawable.ic_community_update)
        binding.pendingDialogTitle.setText(R.string.member_verification_warning_update_modal_title)
        binding.pendingDialogDesc.setText(R.string.member_verification_warning_update_modal_desc)
        binding.memberVerificationPrimaryBtn.setText(R.string.member_verification_warning_update)
        binding.memberVerificationSecondaryBtn.setText(R.string.cancel)
        binding.memberVerificationPrimaryBtn.setOnClickListener { UriHandler.directToPlayStore(requireContext()) }
        binding.memberVerificationSecondaryBtn.setOnClickListener { dismiss() }
    }

    private fun configurePending(state: MemberVerificationPendingViewModel.ViewState.Loaded) {
        binding.memberVerificationPendingImg.setImageResource(R.drawable.ic_member_verification_pending)
        binding.pendingDialogTitle.setText(R.string.member_verification_pending_application_modal_title)
        binding.pendingDialogDesc.setText(R.string.member_verification_pending_application_modal_desc)
        binding.memberVerificationPrimaryBtn.setText(R.string.got_it)
        binding.memberVerificationPrimaryBtn.setOnClickListener { dismiss() }
        binding.memberVerificationSecondaryBtn.setText(R.string.member_verification_cancel_application)
        binding.memberVerificationSecondaryBtn.setOnClickListener {
            viewModel.updateDialogState(MemberVerificationPendingViewModel.DialogState.CANCEL)
        }
        // Leaving is only offered to someone who actually joined; an applicant to a manual-approval
        // guild has nothing to leave, only an application to withdraw.
        binding.memberVerificationTertiaryBtn.visibility = if (state.isMember) View.VISIBLE else View.GONE
        binding.memberVerificationTertiaryBtn.setText(R.string.leave_server)
        binding.memberVerificationTertiaryBtn.setOnClickListener {
            viewModel.updateDialogState(MemberVerificationPendingViewModel.DialogState.LEAVE)
        }
    }

    private fun configureCancel() {
        binding.pendingDialogTitle.setText(R.string.member_verification_pending_application_cancel_modal_title)
        binding.pendingDialogDesc.setText(R.string.member_verification_cancel_pending_application_modal_desc)
        binding.memberVerificationPrimaryBtn.setText(R.string.member_verification_pending_application_modal_cancel)
        binding.memberVerificationSecondaryBtn.setText(R.string.member_verification_pending_application_modal_dismiss)
        binding.memberVerificationPrimaryBtn.setOnClickListener { viewModel.confirm() }
        binding.memberVerificationSecondaryBtn.setOnClickListener { dismiss() }
    }

    private fun configureRejected(reason: String?) {
        binding.pendingDialogTitle.setText(R.string.member_verification_application_rejected_title)
        binding.pendingDialogDesc.text = reason?.takeUnless(String::isBlank)?.let {
            "${getString(R.string.member_verification_application_rejected_reason)} $it"
        }.orEmpty()
        binding.memberVerificationPrimaryBtn.setText(R.string.okay)
        binding.memberVerificationSecondaryBtn.setText(R.string.member_verification_application_reapply)
        binding.memberVerificationPrimaryBtn.setOnClickListener { dismiss() }
        binding.memberVerificationSecondaryBtn.setOnClickListener { viewModel.confirm() }
    }

    private fun configureLeave() {
        binding.pendingDialogTitle.setText(R.string.member_verification_pending_application_leave_server_modal_title)
        binding.pendingDialogDesc.setText(R.string.member_verification_pending_application_leave_server_modal_desc)
        binding.memberVerificationPrimaryBtn.setText(R.string.member_verification_pending_application_modal_leave)
        binding.memberVerificationSecondaryBtn.setText(R.string.member_verification_pending_application_modal_dismiss)
        binding.memberVerificationPrimaryBtn.setOnClickListener { viewModel.confirm() }
        binding.memberVerificationSecondaryBtn.setOnClickListener { dismiss() }
    }

    companion object {
        private const val INTENT_EXTRA_GUILD_ID = "INTENT_EXTRA_GUILD_ID"
        private const val INTENT_EXTRA_DIALOG_STATE = "INTENT_EXTRA_DIALOG_STATE"

        @JvmOverloads
        fun show(
            fragmentManager: FragmentManager,
            guildId: Long,
            dialogState: MemberVerificationPendingViewModel.DialogState? = null,
        ) {
            MemberVerificationPendingDialog().apply {
                arguments = Bundle().apply {
                    putLong(INTENT_EXTRA_GUILD_ID, guildId)
                    putSerializable(INTENT_EXTRA_DIALOG_STATE, dialogState)
                }
            }.show(fragmentManager, MemberVerificationPendingDialog::class.java.simpleName)
        }

        @JvmOverloads
        fun enqueue(guildId: Long, dialogState: MemberVerificationPendingViewModel.DialogState? = null) {
            val notices = StoreStream.getNotices()
            val name = "MEMBERVERIFICATION-$guildId"
            notices.requestToShow(
                StoreNotices.Notice(name = name, validScreens = listOf(WidgetHome::class)) { activity ->
                    show(activity.supportFragmentManager, guildId, dialogState)
                    notices.markSeen(name)
                    true
                },
            )
        }
    }
}
