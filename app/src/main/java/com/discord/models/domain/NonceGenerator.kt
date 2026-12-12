package com.discord.models.domain

import com.discord.utilities.SnowflakeUtils
import com.discord.utilities.time.Clock
import com.discord.utilities.time.ClockFactory

/**
 * Produces the client-side nonces attached to outgoing messages.
 *
 * The value is snowflake-shaped so the server can echo it back and the client can match an
 * optimistic row to the persisted message. Successive calls are strictly increasing even when the
 * clock does not advance between them.
 */
class NonceGenerator {

    fun nonce(): Long = computeNonce()

    companion object {
        private var previousNonce: Long = 0

        @JvmStatic
        @JvmOverloads
        @Synchronized
        fun computeNonce(clock: Clock = ClockFactory.get()): Long {
            // RN (createNonce.tsx) uses the current time; 126.21 added ~17 days, which RN dropped.
            var nonce = SnowflakeUtils.fromTimestamp(clock.currentTimeMillis())
            if (nonce <= previousNonce) nonce = previousNonce + 1
            previousNonce = nonce
            return nonce
        }
    }
}
