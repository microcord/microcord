package com.discord.stores

import com.discord.models.domain.ModelMuteConfig
import com.discord.models.domain.ModelNotificationSettings
import com.discord.models.domain.emoji.ModelEmojiCustom
import com.discord.models.message.Message
import com.discord.models.message.MessageCacheFormat
import com.esotericsoftware.kryo.DefaultSerializer
import com.esotericsoftware.kryo.Kryo
import com.esotericsoftware.kryo.Serializer
import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output

/**
 * Fast binary codecs for the large map caches read during cold start.
 *
 * Each type subclasses `HashMap`, so Kryo records its class name in the file: an older plain
 * `HashMap` cache still deserializes normally and upgrades on the next save.
 */
@DefaultSerializer(CachedLongLongMap.KryoSerializer::class)
class CachedLongLongMap(capacity: Int = 16) : HashMap<Long, Long>(capacity) {
    class KryoSerializer : Serializer<CachedLongLongMap>() {
        override fun write(kryo: Kryo, output: Output, map: CachedLongLongMap) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (key, value) ->
                output.writeLong(key)
                output.writeLong(value)
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedLongLongMap>): CachedLongLongMap {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedLongLongMap((size * 4) / 3 + 2).apply {
                repeat(size) {
                    val key = input.readLong()
                    val value = input.readLong()
                    put(key, value)
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4C4C4D01
        const val VERSION = 2
    }
}

@DefaultSerializer(CachedLongIntMap.KryoSerializer::class)
class CachedLongIntMap(capacity: Int = 16) : HashMap<Long, Int>(capacity) {
    class KryoSerializer : Serializer<CachedLongIntMap>() {
        override fun write(kryo: Kryo, output: Output, map: CachedLongIntMap) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (key, value) ->
                output.writeLong(key)
                output.writeVarInt(value, false)
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedLongIntMap>): CachedLongIntMap {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedLongIntMap((size * 4) / 3 + 2).apply {
                repeat(size) {
                    val key = input.readLong()
                    val value = input.readVarInt(false)
                    put(key, value)
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4C494D01
        const val VERSION = 2
    }
}

@DefaultSerializer(CachedNestedLongMap.KryoSerializer::class)
class CachedNestedLongMap(capacity: Int = 16) : HashMap<Long, Map<Long, Long>>(capacity) {
    class KryoSerializer : Serializer<CachedNestedLongMap>() {
        override fun write(kryo: Kryo, output: Output, map: CachedNestedLongMap) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (outerKey, inner) ->
                output.writeLong(outerKey)
                output.writeVarInt(inner.size, true)
                inner.forEach { (key, value) ->
                    output.writeLong(key)
                    output.writeLong(value)
                }
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedNestedLongMap>): CachedNestedLongMap {
            CacheHeader.check(input, MAGIC, VERSION)
            val outerSize = input.readVarInt(true)
            return CachedNestedLongMap((outerSize * 4) / 3 + 2).apply {
                repeat(outerSize) {
                    val outerKey = input.readLong()
                    val innerSize = input.readVarInt(true)
                    val inner = HashMap<Long, Long>((innerSize * 4) / 3 + 2)
                    repeat(innerSize) {
                        val key = input.readLong()
                        val value = input.readLong()
                        inner[key] = value
                    }
                    put(outerKey, inner)
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4E4C4D01
        const val VERSION = 2
    }
}

@DefaultSerializer(CachedMessageAcks.KryoSerializer::class)
class CachedMessageAcks(capacity: Int = 16) : HashMap<Long, StoreMessageAck.Ack>(capacity) {
    class KryoSerializer : Serializer<CachedMessageAcks>() {
        override fun write(kryo: Kryo, output: Output, map: CachedMessageAcks) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (channelId, ack) ->
                output.writeLong(channelId)
                output.writeLong(ack.messageId)
                val bits = (if (ack.viewed) 1 else 0) or
                    (if (ack.isLockedAck) 2 else 0) or
                    (if (ack.flags != 0) 4 else 0) or
                    (if (ack.lastViewed != 0) 8 else 0) or
                    (if (ack.ackPinTimestampMs != 0L) 16 else 0)
                output.writeByte(bits)
                if (ack.flags != 0) output.writeVarInt(ack.flags, false)
                if (ack.lastViewed != 0) output.writeVarInt(ack.lastViewed, false)
                if (ack.ackPinTimestampMs != 0L) output.writeLong(ack.ackPinTimestampMs)
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedMessageAcks>): CachedMessageAcks {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedMessageAcks((size * 4) / 3 + 2).apply {
                repeat(size) {
                    val channelId = input.readLong()
                    val messageId = input.readLong()
                    val bits = input.readByte().toInt()
                    val flags = if ((bits and 4) != 0) input.readVarInt(false) else 0
                    val lastViewed = if ((bits and 8) != 0) input.readVarInt(false) else 0
                    val ackPinTimestampMs = if ((bits and 16) != 0) input.readLong() else 0L
                    put(
                        channelId,
                        StoreMessageAck.Ack(
                            messageId = messageId,
                            viewed = (bits and 1) != 0,
                            isLockedAck = (bits and 2) != 0,
                            flags = flags,
                            lastViewed = lastViewed,
                            ackPinTimestampMs = ackPinTimestampMs,
                        ),
                    )
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x41434B01
        const val VERSION = 2
    }
}

@DefaultSerializer(CachedGuildSettings.KryoSerializer::class)
class CachedGuildSettings(capacity: Int = 16) : HashMap<Long, ModelNotificationSettings>(capacity) {
    class KryoSerializer : Serializer<CachedGuildSettings>() {
        override fun write(kryo: Kryo, output: Output, map: CachedGuildSettings) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (guildId, settings) ->
                output.writeLong(guildId)
                val bools = (if (settings.isSuppressEveryone) 1 else 0) or
                    (if (settings.isSuppressRoles) 2 else 0) or
                    (if (settings.rawMuted) 4 else 0) or
                    (if (settings.isMuted) 8 else 0) or
                    (if (settings.isMobilePush) 16 else 0) or
                    (if (settings.isMuteScheduledEvents) 32 else 0)
                output.writeByte(bools)
                writeMuteConfig(output, settings.muteConfig)
                output.writeVarInt(settings.messageNotifications, false)
                output.writeLong(settings.guildId)
                output.writeVarInt(settings.version, false)
                output.writeVarInt(settings.notifyHighlights, false)
                output.writeVarInt(settings.flags, false)
                val overrides = settings.channelOverrides
                output.writeVarInt(overrides.size, true)
                overrides.forEach { override ->
                    val oBools = (if (override.rawMuted) 1 else 0) or (if (override.isMuted) 2 else 0)
                    output.writeByte(oBools)
                    writeMuteConfig(output, override.muteConfig)
                    output.writeVarInt(override.messageNotifications, false)
                    output.writeVarInt(override.flags, false)
                    output.writeLong(override.channelId)
                }
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedGuildSettings>): CachedGuildSettings {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedGuildSettings((size * 4) / 3 + 2).apply {
                repeat(size) {
                    val key = input.readLong()
                    val bools = input.readByte().toInt()
                    val muteConfig = readMuteConfig(input)
                    val messageNotifications = input.readVarInt(false)
                    val guildId = input.readLong()
                    val version = input.readVarInt(false)
                    val notifyHighlights = input.readVarInt(false)
                    val flags = input.readVarInt(false)
                    val overrideCount = input.readVarInt(true)
                    val overrides = ArrayList<ModelNotificationSettings.ChannelOverride>(overrideCount)
                    repeat(overrideCount) {
                        val oBools = input.readByte().toInt()
                        val oMuteConfig = readMuteConfig(input)
                        val oNotifications = input.readVarInt(false)
                        val oFlags = input.readVarInt(false)
                        val oChannelId = input.readLong()
                        overrides.add(
                            ModelNotificationSettings.ChannelOverride(
                                muted = (oBools and 1) != 0,
                                muteConfig = oMuteConfig,
                                derivedMute = (oBools and 2) != 0,
                                messageNotifications = oNotifications,
                                flags = oFlags,
                                channelId = oChannelId,
                            ),
                        )
                    }
                    put(
                        key,
                        ModelNotificationSettings(
                            isSuppressEveryone = (bools and 1) != 0,
                            isSuppressRoles = (bools and 2) != 0,
                            muted = (bools and 4) != 0,
                            muteConfig = muteConfig,
                            derivedMute = (bools and 8) != 0,
                            isMobilePush = (bools and 16) != 0,
                            messageNotifications = messageNotifications,
                            guildId = guildId,
                            channelOverrides = overrides,
                            version = version,
                            notifyHighlights = notifyHighlights,
                            flags = flags,
                            isMuteScheduledEvents = (bools and 32) != 0,
                        ),
                    )
                }
            }
        }

        private fun writeMuteConfig(output: Output, config: ModelMuteConfig?) {
            if (config == null) {
                output.writeBoolean(false)
                return
            }
            output.writeBoolean(true)
            val endTimeMs = config.endTimeMs
            output.writeBoolean(endTimeMs != null)
            if (endTimeMs != null) output.writeLong(endTimeMs)
            output.writeString(config.endTime)
        }

        private fun readMuteConfig(input: Input): ModelMuteConfig? {
            if (!input.readBoolean()) return null
            val endTimeMs = if (input.readBoolean()) input.readLong() else null
            val endTime = input.readString()
            return ModelMuteConfig(endTimeMs, endTime)
        }
    }

    internal companion object {
        const val MAGIC = 0x47535401
        const val VERSION = 2
    }
}

@DefaultSerializer(CachedMessagesMap.KryoSerializer::class)
class CachedMessagesMap(capacity: Int = 16) : HashMap<Long, List<Message>>(capacity) {
    class KryoSerializer : Serializer<CachedMessagesMap>() {
        override fun write(kryo: Kryo, output: Output, map: CachedMessagesMap) {
            CacheHeader.write(output, MAGIC, MessageCacheFormat.LAYOUT_HASH)
            output.writeVarInt(map.size, true)
            map.forEach { (channelId, messages) ->
                output.writeLong(channelId)
                output.writeVarInt(messages.size, true)
                messages.forEach { MessageCacheFormat.write(kryo, output, it) }
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedMessagesMap>): CachedMessagesMap {
            CacheHeader.check(input, MAGIC, MessageCacheFormat.LAYOUT_HASH)
            val channelCount = input.readVarInt(true)
            return CachedMessagesMap((channelCount * 4) / 3 + 2).apply {
                repeat(channelCount) {
                    val channelId = input.readLong()
                    val count = input.readVarInt(true)
                    val list = ArrayList<Message>(count)
                    repeat(count) { list.add(MessageCacheFormat.read(kryo, input)) }
                    put(channelId, list)
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4D534701
    }
}

@DefaultSerializer(CachedLongSet.KryoSerializer::class)
class CachedLongSet(capacity: Int = 16) : HashSet<Long>(capacity) {
    class KryoSerializer : Serializer<CachedLongSet>() {
        override fun write(kryo: Kryo, output: Output, set: CachedLongSet) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(set.size, true)
            set.forEach { output.writeLong(it) }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedLongSet>): CachedLongSet {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedLongSet((size * 4) / 3 + 2).apply {
                repeat(size) { add(input.readLong()) }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4C534501
        const val VERSION = 1
    }
}

@DefaultSerializer(CachedLongLinkedSet.KryoSerializer::class)
class CachedLongLinkedSet(capacity: Int = 16) : LinkedHashSet<Long>(capacity) {
    class KryoSerializer : Serializer<CachedLongLinkedSet>() {
        override fun write(kryo: Kryo, output: Output, set: CachedLongLinkedSet) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(set.size, true)
            set.forEach { output.writeLong(it) }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedLongLinkedSet>): CachedLongLinkedSet {
            CacheHeader.check(input, MAGIC, VERSION)
            val size = input.readVarInt(true)
            return CachedLongLinkedSet((size * 4) / 3 + 2).apply {
                repeat(size) { add(input.readLong()) }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x4C4C5301
        const val VERSION = 1
    }
}

@DefaultSerializer(CachedGuildEmojisMap.KryoSerializer::class)
class CachedGuildEmojisMap(capacity: Int = 16) : LinkedHashMap<Long, Map<Long, ModelEmojiCustom>>(capacity) {
    class KryoSerializer : Serializer<CachedGuildEmojisMap>() {
        override fun write(kryo: Kryo, output: Output, map: CachedGuildEmojisMap) {
            CacheHeader.write(output, MAGIC, VERSION)
            output.writeVarInt(map.size, true)
            map.forEach { (guildId, emojis) ->
                output.writeLong(guildId)
                output.writeVarInt(emojis.size, true)
                emojis.forEach { (_, emoji) ->
                    output.writeLong(emoji.id)
                    output.writeString(emoji.name)
                    val roles = emoji.roles
                    val flags = (if (emoji.isRequireColons) 1 else 0) or
                        (if (emoji.isManaged) 2 else 0) or
                        (if (emoji.isAnimated) 4 else 0) or
                        (if (emoji.available != false) 8 else 0) or
                        (if (roles.isNotEmpty()) 16 else 0) or
                        (if (emoji.isGenuinelyUsable()) 32 else 0)
                    output.writeByte(flags)
                    if (roles.isNotEmpty()) {
                        output.writeVarInt(roles.size, true)
                        roles.forEach { output.writeLong(it) }
                    }
                }
            }
        }

        override fun read(kryo: Kryo, input: Input, type: Class<CachedGuildEmojisMap>): CachedGuildEmojisMap {
            CacheHeader.check(input, MAGIC, VERSION)
            val guildCount = input.readVarInt(true)
            return CachedGuildEmojisMap((guildCount * 4) / 3 + 2).apply {
                repeat(guildCount) {
                    val guildId = input.readLong()
                    val emojiCount = input.readVarInt(true)
                    val emojis = LinkedHashMap<Long, ModelEmojiCustom>((emojiCount * 4) / 3 + 2)
                    repeat(emojiCount) {
                        val id = input.readLong()
                        val name = input.readString() ?: ""
                        val flags = input.readByte().toInt()
                        val roles = if ((flags and 16) != 0) {
                            val roleCount = input.readVarInt(true)
                            ArrayList<Long>(roleCount).apply { repeat(roleCount) { add(input.readLong()) } }
                        } else {
                            emptyList()
                        }
                        emojis[id] = ModelEmojiCustom(
                            id = id,
                            name = name,
                            roles = roles,
                            requireColons = (flags and 1) != 0,
                            managed = (flags and 2) != 0,
                            disambiguationIndex = 0,
                            nameDisambiguated = null,
                            animated = (flags and 4) != 0,
                            usable = (flags and 32) != 0,
                            available = (flags and 8) != 0,
                            guildId = guildId,
                        )
                    }
                    put(guildId, emojis)
                }
            }
        }
    }

    internal companion object {
        const val MAGIC = 0x454D4A01
        const val VERSION = 1
    }
}
