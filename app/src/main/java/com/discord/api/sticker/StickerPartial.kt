package com.discord.api.sticker

import com.discord.utilities.persister.CachedFormat
import java.io.Serializable

@CachedFormat
data class StickerPartial(
    val id: Long,
    override val formatType: StickerFormatType,
    val name: String,
) : Serializable, BaseSticker {
    override fun getFileExtension() = formatType.fileExtension()
    override fun toStickerPartial() = this
    override fun getStickerId() = id
}
