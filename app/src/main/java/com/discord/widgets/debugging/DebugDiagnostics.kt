package com.discord.widgets.debugging

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.discord.R
import com.discord.app.AppLog
import com.discord.plugins.PluginLoadingPolicy
import com.discord.plugins.PluginRuntime
import com.discord.stores.StoreStream
import com.discord.utilities.cache.SharedPreferencesProvider
import com.discord.utilities.feature.ClientSettings
import com.discord.utilities.feature.FeatureFlags
import com.discord.utilities.rest.ClientBackend
import com.discord.utilities.systemlog.SystemLogUtils
import com.discord.utilities.theme.ThemeRuntime
import dev.mantikafasi.manticord.plugins.api.PLUGIN_API_LEVEL
import java.io.File

/**
 * Everything a bug report needs beyond the raw log lines: which switches and layout overrides are
 * active, which server/gateway the session is on, and which plugins loaded. Values that could carry
 * credentials or user ids (proxy settings, muted-user lists, plugin storage, tokens) are omitted.
 */
internal fun debugDiagnostics(context: Context): List<String> = listOf(
    debugFeatureFlagsSection(),
    debugClientSettingsSection(),
    debugRuntimeSection(),
    debugPluginsSection(),
    debugThemesSection(context),
)

internal fun debugFeatureFlagsSection(): String = buildString {
    appendLine("Feature flags:")
    debugFeatureFlagValues().forEach { (name, value) -> appendLine("  $name=$value") }
}.trimEnd()

internal fun debugFeatureFlagValues(): List<Pair<String, Boolean>> = listOf(
    "voiceMessages" to FeatureFlags.voiceMessagesEnabled(),
    "tapTap" to FeatureFlags.tapTapEnabled(),
    "tapTapReplyOwn" to FeatureFlags.tapTapReplyOwnEnabled(),
    "noReplyPing" to FeatureFlags.noReplyPingEnabled(),
    "fetchUncachedUsers" to FeatureFlags.fetchUncachedUsersEnabled(),
    "viewProfileImages" to FeatureFlags.viewProfileImagesEnabled(),
    "disableServerProfiles" to FeatureFlags.disableServerProfilesEnabled(),
    "favoritesServer" to FeatureFlags.favoritesServerEnabled(),
    "chatboxCustomizations" to FeatureFlags.chatboxCustomizationsEnabled(),
    "headerCustomizations" to FeatureFlags.headerCustomizationsEnabled(),
    "typingUserAvatars" to FeatureFlags.typingUserAvatarsEnabled(),
    "whoReacted" to FeatureFlags.whoReactedEnabled(),
    "hideSuggestedChannels" to FeatureFlags.hideSuggestedChannelsEnabled(),
    "hideBlockedMessages" to FeatureFlags.hideBlockedMessagesEnabled(),
    "hideIgnoredMessages" to FeatureFlags.hideIgnoredMessagesEnabled(),
    "disableTabletMode" to FeatureFlags.disableTabletModeEnabled(),
    "chatHeaderStatusIndicators" to FeatureFlags.chatHeaderStatusIndicatorsEnabled(),
    "moreGifProviders" to FeatureFlags.moreGifProvidersEnabled(),
    "gifUrlToInput" to FeatureFlags.gifUrlToInputEnabled(),
    "quickMessageActions" to FeatureFlags.quickMessageActionsEnabled(),
    "copyInlineCode" to FeatureFlags.copyInlineCodeEnabled(),
    "mediaMosaic" to FeatureFlags.mediaMosaicEnabled(),
    "dataSaver" to FeatureFlags.dataSaverEnabled(),
    "dataSaverMeteredOnly" to FeatureFlags.dataSaverMeteredOnly(),
    "skipDeleteConfirmation" to FeatureFlags.skipDeleteConfirmationEnabled(),
    "messageCustomizations" to FeatureFlags.messageCustomizationsEnabled(),
    "messageLimitCounter" to FeatureFlags.messageLimitCounterEnabled(),
    "avatarDecorations" to FeatureFlags.avatarDecorationsEnabled(),
    "nameplates" to FeatureFlags.nameplatesEnabled(),
    "profileEffects" to FeatureFlags.profileEffectsEnabled(),
    "profileFrames" to FeatureFlags.profileFramesEnabled(),
    "nitroSpoof" to FeatureFlags.nitroSpoofEnabled(),
    "silentTyping" to FeatureFlags.silentTypingEnabled(),
    "capitalizeSentences" to FeatureFlags.capitalizeSentencesEnabled(),
    "smoothKeyboard" to FeatureFlags.smoothKeyboardEnabled(),
    "maximumRefreshRate" to FeatureFlags.maximumRefreshRateEnabled(),
    "folderIconOnly" to FeatureFlags.folderIconOnlyEnabled(),
    "legacyUi" to FeatureFlags.legacyUiEnabled(),
    "readableRoleColors" to FeatureFlags.readableRoleColorsEnabled(),
    "cloudSettingsBackup" to FeatureFlags.cloudSettingsBackupEnabled(),
)

private val SETTING_KEY_PREFIXES = listOf(
    "feature_chatbox_customizations_layout",
    "message_customization_",
    "header_customization_",
    "plugin_surface_",
    "channel_sidebar_customization_",
    "dm_list_customization_",
    "developer_",
    "DEBUG_OPTION_",
)

private val SETTING_KEYS = setOf(
    "feature_gif_provider",
    "role_color_mode",
    "plugins_loading_enabled",
    "screenshot_detection_enabled",
    "grid_mode",
    "offloadAdmControls",
    "automaticUpdateChecks",
    "CACHE_KEY_LOCALE",
    "CACHE_KEY_FONT_SCALE",
    "CACHE_KEY_THEME",
    "CACHE_KEY_THEME_SYNC",
    "CACHE_KEY_THEME_FOLLOW_SYSTEM",
    "CACHE_KEY_INLINE_ATTACHMENT_MEDIA",
    "CACHE_KEY_INLINE_EMBED_MEDIA",
    "CACHE_KEY_RENDER_EMBEDS",
    "CACHE_KEY_SYNC_TEXT_AND_IMAGES",
)

internal fun debugClientSettingsSection(): String = buildString {
    appendLine("Client settings:")
    val lines = debugClientSettings()
    if (lines.isEmpty()) appendLine("  (unavailable)")
    else lines.forEach { appendLine("  $it") }
}.trimEnd()

internal fun debugClientSettings(): List<String> {
    val preferences = SharedPreferencesProvider.getOrNull() ?: return emptyList()
    val durable = runCatching { SharedPreferencesProvider.getPrefsSessionDurable() }.getOrNull()
    return ClientSettings.registered
        .filter { setting ->
            setting.scope == ClientSettings.Scope.DEFAULT || setting.scope == ClientSettings.Scope.DURABLE
        }
        .filter { setting ->
            setting.key in SETTING_KEYS || SETTING_KEY_PREFIXES.any(setting.key::startsWith)
        }
        .sortedBy { it.key }
        .mapNotNull { setting ->
            val store = if (setting.scope == ClientSettings.Scope.DURABLE) durable else preferences
            val value = store?.let { runCatching { setting.get(it) }.getOrNull() } ?: return@mapNotNull null
            "${setting.key}=$value"
        }
}

internal fun debugRuntimeSection(): String = buildString {
    appendLine("Runtime:")
    val backend = runCatching { ClientBackend.active }.getOrNull()
    if (backend != null) {
        appendLine("  backend=${if (ClientBackend.isDiscord) "Discord" else "Custom"}")
        appendLine("  backendApi=${backend.api}")
        appendLine("  backendGateway=${backend.gateway}")
    } else {
        appendLine("  backend=unavailable")
    }
    val gateway = runCatching { StoreStream.getGatewayConnection() }.getOrNull()
    if (gateway != null) {
        appendLine("  gatewayConnected=${gateway.isConnected()}")
        appendLine("  gatewayReady=${gateway.isConnectionReady()}")
    } else {
        appendLine("  gateway=unavailable")
    }
    val loggedIn = runCatching {
        StoreStream.getAuthentication().getAuthState() != null
    }.getOrNull()
    appendLine("  loggedIn=${loggedIn ?: "unknown"}")
}.trimEnd()

internal fun debugPluginsSection(): String = buildString {
    appendLine("Plugins: API=$PLUGIN_API_LEVEL loading=${if (PluginLoadingPolicy.isEnabled()) "enabled" else "disabled"}")
    val snapshots = runCatching { PluginRuntime.snapshots() }.getOrNull()
    if (snapshots == null) {
        appendLine("  (unavailable)")
        return@buildString
    }
    appendLine("  count=${snapshots.size}")
    snapshots.forEach { snapshot ->
        val manifest = snapshot.manifest
        val source = snapshot.sourcePackage?.let { " source=$it" } ?: ""
        appendLine(
            "  - id=${manifest.id} name=${oneLine(manifest.name)} " +
                "version=${manifest.versionName} (code ${manifest.versionCode}) state=${snapshot.state}$source",
        )
        snapshot.blockReason?.let { appendLine("    blocked=$it") }
        snapshot.error?.let { appendLine("    error=${oneLine(it)}") }
    }
}.trimEnd()

internal fun debugThemesSection(context: Context): String = buildString {
    appendLine("Themes:")
    if (!ThemeRuntime.isSupported) {
        appendLine("  supported=false")
        return@buildString
    }
    val store = runCatching { ThemeRuntime.store(context) }.getOrNull()
    appendLine("  supported=true")
    appendLine("  active=${store?.activeIds?.joinToString(",").orEmpty().ifEmpty { "none" }}")
    appendLine("  base=${ThemeRuntime.activeBase ?: "none"}")
    val warnings = ThemeRuntime.lastWarnings
    if (warnings.isNotEmpty()) appendLine("  warnings=${warnings.joinToString(" | ")}")
}.trimEnd()

private fun oneLine(value: String, maxChars: Int = 500): String =
    value.replace('\n', ' ').take(maxChars)

/** Full diagnostic text: device/runtime header, feature flags/settings, then all captured logs. */
internal fun buildDebugReport(context: Context): String {
    val header = debugHeader(context).joinToString(System.lineSeparator() + System.lineSeparator())
    return debugLogExport(AppLog.getLogs(), SystemLogUtils.fetchPreviousSessionLogs(), header)
}

/**
 * Writes the report into the provider-shared cache folder and returns its content URI. Keeps only
 * the latest export; older files were already shared or abandoned.
 */
internal fun writeDebugReportFile(context: Context, output: String): Uri {
    val appContext = context.applicationContext
    val directory = File(appContext.cacheDir, "debug_logs").apply { mkdirs() }
    directory.listFiles()?.forEach { it.delete() }
    val file = File(directory, "manticord-debug-${System.currentTimeMillis()}.txt").apply { writeText(output) }
    return FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
}

/** Opens the system share chooser for a report file produced by [writeDebugReportFile]. */
internal fun shareDebugReportUri(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(send, context.getString(R.string.share))
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
