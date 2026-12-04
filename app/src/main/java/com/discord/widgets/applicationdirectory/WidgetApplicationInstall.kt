package com.discord.widgets.applicationdirectory

import android.content.Intent
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import com.discord.R
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication.Companion.GUILD_INSTALL
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication.Companion.USER_INSTALL
import com.discord.app.AppFragment
import com.discord.databinding.WidgetApplicationInstallBinding
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.widgets.applicationdirectory.ApplicationInstallCoordinator.InstallRequest
import com.discord.widgets.auth.WidgetOauth2Authorize
import java.io.Serializable

class WidgetApplicationInstall : AppFragment(R.layout.widget_application_install) {
    private val authorize = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val completion = WidgetOauth2Authorize.completionResult(
            result.data?.getStringExtra(WidgetOauth2Authorize.RESULT_COMPLETION),
        )
        if (completion != WidgetOauth2Authorize.CompletionResult.CANCELLED) {
            activity?.setResult(result.resultCode, result.data)
            activity?.finish()
        }
    }

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        @Suppress("DEPRECATION")
        val options = arguments?.getSerializable(ARG_OPTIONS) as? InstallOptions
        if (options == null) {
            activity?.finish()
            return
        }
        val binding = WidgetApplicationInstallBinding.bind(view)
        binding.toolbar.setNavigationOnClickListener { activity?.finish() }
        binding.appName.text = options.name
        binding.appDescription.text = options.description
        binding.appDescription.isVisible = !options.description.isNullOrBlank()
        MGImages.setImage(binding.appIcon, options.iconUrl)

        fun bindTarget(row: View, integrationType: Int) {
            val request = options.requests.firstOrNull { it.integrationType == integrationType }
            row.isVisible = request != null
            if (request != null) row.setOnClickListener {
                ApplicationInstallCoordinator.selectTarget(requireContext(), childFragmentManager, request, authorize)
            }
        }
        bindTarget(binding.installUser, USER_INSTALL)
        bindTarget(binding.installGuild, GUILD_INSTALL)
    }

    private data class InstallOptions(
        val name: String,
        val description: String?,
        val iconUrl: String?,
        val requests: ArrayList<InstallRequest>,
    ) : Serializable

    companion object {
        private const val ARG_OPTIONS = "application_install_options"

        internal fun options(application: ApplicationDirectoryApplication, requests: List<InstallRequest>): Intent =
            Intent().putExtra(
                ARG_OPTIONS,
                InstallOptions(
                    name = application.name,
                    description = application.description,
                    iconUrl = application.icon?.let { IconUtils.getApplicationIcon(application.id, it) },
                    requests = ArrayList(requests),
                ),
            )
    }
}
