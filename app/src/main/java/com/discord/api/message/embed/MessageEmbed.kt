package com.discord.api.message.embed

import com.discord.api.botuikit.Component
import com.discord.api.message.attachment.MessageAttachment
import com.discord.api.utcdatetime.UtcDateTime
import com.discord.utilities.persister.CachedFormat
import com.google.gson.annotations.SerializedName

@CachedFormat
data class MessageEmbed(
    val title: String?,
    val type: EmbedType?,
    val description: String?,
    val url: String?,
    val timestamp: UtcDateTime?,
    val color: Int?,
    val footer: EmbedFooter?,
    val image: EmbedImage?,
    val thumbnail: EmbedThumbnail?,
    val video: EmbedVideo?,
    val provider: EmbedProvider?,
    val author: EmbedAuthor?,
    val fields: List<EmbedField>?,
    /** Present only on `components` link-preview embeds. */
    val components: List<Component>? = null,
    val flags: Int? = null,
)

/** [flags] are the media's attachment flags; `IS_ANIMATED` marks a WebP or AVIF that has frames. */
@CachedFormat
data class EmbedImage(
    val url: String?,
    val proxyUrl: String?,
    val width: Int?,
    val height: Int?,
    val placeholder: String? = null,
    val flags: Int? = null,
) {
    val isAnimated: Boolean get() = flags?.and(MessageAttachment.FLAG_IS_ANIMATED) == MessageAttachment.FLAG_IS_ANIMATED
}

@CachedFormat
data class EmbedThumbnail(
    val url: String?,
    val proxyUrl: String?,
    val height: Int?,
    val width: Int?,
    val placeholder: String? = null,
    val flags: Int? = null,
) {
    val isAnimated: Boolean get() = flags?.and(MessageAttachment.FLAG_IS_ANIMATED) == MessageAttachment.FLAG_IS_ANIMATED
}

@CachedFormat
data class EmbedVideo(val url: String?, val proxyUrl: String?, val height: Int?, val width: Int?, val placeholder: String? = null)
@CachedFormat
data class EmbedAuthor(val name: String?, val url: String?, val iconUrl: String?, val proxyIconUrl: String?)
@CachedFormat
data class EmbedFooter(val text: String, val iconUrl: String?, val proxyIconUrl: String?)
@CachedFormat
data class EmbedProvider(val name: String?, val url: String?)
@CachedFormat
data class EmbedField(val name: String, val value: String, @SerializedName("inline") val inline: Boolean?)
