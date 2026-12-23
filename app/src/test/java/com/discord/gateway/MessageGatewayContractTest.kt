package com.discord.gateway

import com.discord.api.message.Message
import com.discord.api.message.reaction.MessageReactionUpdate
import com.discord.api.user.TypingUser
import com.discord.gateway.io.IncomingParser
import com.discord.models.domain.ModelMessageDelete
import com.discord.models.deserialization.gson.registerDiscordApiTypeAdapters
import com.google.gson.FieldNamingPolicy
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.discord.api.channel.ChannelPinsUpdate
import org.junit.Test

class MessageGatewayContractTest {
    private val parser = IncomingParser(
        GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerDiscordApiTypeAdapters()
            .create(),
    )

    @Test fun guildSpaceWhiteboardAndLocalGiftPromptsKeepParticipantIds() {
        val board = parse("MESSAGE_CREATE", """{"id":1,"channel_id":2,"type":69,
            "guild_space_data":{"whiteboard_busy":{"connected_user_count":4,"sampled_user_ids":["3","4"]}}}""") as Message
        assertEquals(listOf(3L, 4L), board.guildSpaceData?.participantIds())
        assertEquals(4, board.guildSpaceData?.whiteboardBusy?.connectedUserCount)
        val prompt = parse("MESSAGE_CREATE", """{"id":1,"channel_id":2,"type":50,
            "gifting_prompt":{"giftIntentType":1,"recipientUserId":"5"}}""") as Message
        assertEquals(5L, prompt.giftingPrompt?.recipientUserId)
    }

    @Test fun guildSpaceSurvivesGatewayUpdatesAndMessageConversion() {
        val data = """{"leaderboard":{"event":1,"stat":3,"user_id":"765432109876543210","value":18,"secondary_value":127500000}}"""
        for (field in listOf("guild_space_data", "guildSpaceData")) {
            val api = parse("MESSAGE_CREATE", """{"id":"1","channel_id":"2","type":69,"content":"","$field":$data}""") as Message
            val message = com.discord.models.message.Message(api)
            val board = requireNotNull(message.guildSpaceData?.leaderboard)
            assertEquals(765432109876543210L, board.userId)
            assertEquals(18L, board.value)
            assertEquals(127500000L, board.secondaryValue)
            assertEquals(api.guildSpaceData, message.merge(Message(1, 2, pinned = true)).synthesizeApiMessage().guildSpaceData)
            val update = parse("MESSAGE_UPDATE", """{"id":"1","channel_id":"2","guild_space_data":{"music":{"event":1,"track_title":"Fixture"}}}""") as Message
            assertEquals("Fixture", message.merge(update).guildSpaceData?.music?.trackTitle)
        }
    }

    @Test
    fun parsesMessageCreateAndPartialUpdate() {
        val create = parse(
            "MESSAGE_CREATE",
            """{"id":101,"channel_id":202,"guild_id":303,"author":{"id":404,"username":"fixture-user","discriminator":"0001"},"content":"sanitized fixture","timestamp":"2021-08-01T12:00:00.000000+00:00","edited_timestamp":null,"tts":false,"mention_everyone":false,"mentions":[],"mention_roles":[],"attachments":[],"embeds":[],"reactions":[],"pinned":false,"type":0}""",
        ) as Message
        assertEquals(101L, create.id)
        assertEquals(202L, create.channelId)
        assertEquals("sanitized fixture", create.content)

        val update = parse(
            "MESSAGE_UPDATE",
            """{"id":101,"channel_id":202,"content":null,"edited_timestamp":"2021-08-01T12:01:00.000000+00:00"}""",
        ) as Message
        assertEquals(101L, update.id)
        assertNull(update.content)
        assertNull(update.author)
        assertTrue(update.editedTimestamp != null)
    }

    @Test
    fun parsesSingleAndBulkDeletesWithCompatibleMessageIds() {
        val single = parse("MESSAGE_DELETE", """{"id":101,"channel_id":202,"guild_id":303}""") as ModelMessageDelete
        val bulk = parse("MESSAGE_DELETE_BULK", """{"ids":[101,102],"channel_id":202,"guild_id":303}""") as ModelMessageDelete

        assertEquals(listOf(101L), single.messageIds)
        assertEquals(listOf(101L, 102L), bulk.messageIds)
        assertEquals(202L, single.channelId)
    }

    @Test
    fun parsesEveryReactionEventShape() {
        val add = parse(
            "MESSAGE_REACTION_ADD",
            """{"user_id":404,"channel_id":202,"message_id":101,"guild_id":303,"member":{"guild_id":303,"user":{"id":404,"username":"fixture-user"},"roles":[],"pending":false},"emoji":{"id":505,"name":"wave","animated":false}}""",
        ) as MessageReactionUpdate
        val remove = parse(
            "MESSAGE_REACTION_REMOVE",
            """{"user_id":404,"channel_id":202,"message_id":101,"guild_id":303,"emoji":{"id":null,"name":"wave","animated":false}}""",
        ) as MessageReactionUpdate
        val removeAll = parse(
            "MESSAGE_REACTION_REMOVE_ALL",
            """{"channel_id":202,"message_id":101,"guild_id":303}""",
        ) as MessageReactionUpdate
        val removeEmoji = parse(
            "MESSAGE_REACTION_REMOVE_EMOJI",
            """{"channel_id":202,"message_id":101,"guild_id":303,"emoji":{"id":505,"name":"wave","animated":false}}""",
        ) as MessageReactionUpdate

        assertEquals(404L, add.userId)
        assertEquals("wave", remove.emoji.name)
        assertEquals(101L, removeAll.messageId)
        assertEquals("505", removeEmoji.emoji.id)
        // REMOVE_ALL carries no emoji on the wire; the shared payload type leaves it absent.
        assertNull(removeAll.emoji as Any?)
    }

    @Test
    fun parsesTypingStart() {
        val typing = parse(
            "TYPING_START",
            """{"channel_id":202,"guild_id":303,"user_id":404,"timestamp":1627819200,"member":{"guild_id":303,"user":{"id":404,"username":"fixture-user"},"roles":[],"pending":false}}""",
        ) as TypingUser

        assertEquals(404L, typing.userId)
        assertEquals(404L, typing.member?.user?.id)
    }

    @Test
    fun parsesChannelPinsUpdate() {
        val parsed = parser.parse(
            """{"op":0,"s":7,"t":"CHANNEL_PINS_UPDATE","d":{"guild_id":303,"channel_id":202,"last_pin_timestamp":"2024-01-02T03:04:05.000000+00:00"}}""",
        ).data as ChannelPinsUpdate

        assertEquals(202L, parsed.channelId)
        assertEquals(303L, parsed.guildId)
    }

    private fun parse(type: String, data: String): Any =
        requireNotNull(parser.parse("""{"op":0,"s":7,"t":"$type","d":$data}""").data)
}
