package com.discord.api.message

import com.discord.utilities.persister.CachedFormat

/** Guild Space notices refer to participants by ID, independently of the author and mentions. */
@CachedFormat
data class GuildSpaceData(
    val leaderboard: Leaderboard? = null,
    val music: Music? = null,
    val whiteboardBusy: WhiteboardBusy? = null,
) {
    @CachedFormat
    data class Leaderboard(
        val event: Int?,
        val stat: Int?,
        val userId: Long?,
        val value: Long?,
        val secondaryUserId: Long? = null,
        val secondaryValue: Long? = null,
    ) {
        companion object {
            const val COMPETITION_ENDED = 1
            const val COMPETITION_STARTED = 2
            const val LEADER_CHANGED = 3

            const val HOURS_PLAYED = 1
            const val DAYS_PLAYED = 2
            const val UNIQUE_GAMES_PLAYED = 3
        }
    }

    @CachedFormat
    data class Music(
        val event: Int?,
        val trackTitle: String?,
        val artistName: String?,
        val userId: Long?,
    ) {
        companion object {
            const val TOP_SONG_CHANGED = 1
            const val TOP_ARTIST_CHANGED = 2
            const val TOP_LISTENER_CHANGED = 3
        }
    }

    @CachedFormat
    data class WhiteboardBusy(
        val sampledUserIds: List<Long>?,
        val connectedUserCount: Int?,
    )

    fun participantIds(): List<Long> = when {
        whiteboardBusy != null -> whiteboardBusy.sampledUserIds.orEmpty()
        leaderboard != null -> listOfNotNull(leaderboard.userId, leaderboard.secondaryUserId)
        else -> listOfNotNull(music?.userId)
    }
}
