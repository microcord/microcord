package com.discord.utilities.messagesend

import com.discord.utilities.SnowflakeUtils

class NonceGenerator(private val now: () -> Long = System::currentTimeMillis) {
    fun nonce(): Long = computeNonce(now())

    companion object {
        private var previousNonce = 0L

        @Synchronized
        fun computeNonce(nowMillis: Long = System.currentTimeMillis()): Long {
            // RN (createNonce.tsx) uses the current time; 126.21 added ~17 days, which RN dropped.
            val candidate = SnowflakeUtils.fromTimestamp(nowMillis)
            return maxOf(candidate, previousNonce + 1).also { previousNonce = it }
        }
    }
}
