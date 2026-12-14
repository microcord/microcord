package dev.mantikafasi.manticord.plugins.api

import com.discord.api.message.embed.MessageEmbed
import com.discord.models.message.Message

internal data class HostEmbedTransformer(
    override val id: String,
    override val priority: Int,
    val transform: (Message, MessageEmbed, Int) -> MessageEmbed,
) : PluginEmbedTransformer

/**
 * Transforms a [MessageEmbed] before the chat list parses and renders it. Returning the original
 * instance is a no-op; use [MessageEmbed.copy] to replace text, fields, footer, color, links, or
 * media while keeping native markdown, mentions, spoilers, and timestamps intact.
 *
 * Runs on the main thread when an embed row binds, so keep it cheap. Call
 * [PluginUi.refreshMessages] after updating plugin state that [transform] reads.
 */
fun pluginEmbedTransformer(
    id: String,
    transform: (message: Message, embed: MessageEmbed, embedIndex: Int) -> MessageEmbed,
    configure: PluginEmbedTransformerBuilder.() -> Unit = {},
): PluginEmbedTransformer {
    require(id.isNotBlank()) { "embed transformer ID must not be blank" }
    val builder = PluginEmbedTransformerBuilder().apply(configure)
    return HostEmbedTransformer(id, builder.priority, transform)
}
