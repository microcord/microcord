package com.discord.utilities.attachments

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketException

class CloudUploaderRetryTest {
    private fun http(code: Int) = HttpException(Response.error<Any>(code, "".toResponseBody()))

    @Test
    fun `storage refusals are final unless they invite a retry`() {
        assertFalse(CloudUploader.isRetryable(http(413), reserving = false))
        assertFalse(CloudUploader.isRetryable(http(404), reserving = false))
        assertTrue(CloudUploader.isRetryable(http(429), reserving = false))
        assertTrue(CloudUploader.isRetryable(http(503), reserving = false))
        // A lapsed upload URL is re-reserved; the same code from the reservation is not retried.
        assertTrue(CloudUploader.isRetryable(http(403), reserving = false))
        assertFalse(CloudUploader.isRetryable(http(403), reserving = true))
    }

    @Test
    fun `only transport failures are retried, not local file failures`() {
        assertTrue(CloudUploader.isRetryable(SocketException("Connection reset"), reserving = false))
        assertTrue(CloudUploader.isRetryable(IOException("unexpected end of stream"), reserving = false))
        assertFalse(CloudUploader.isRetryable(FileNotFoundException("gone"), reserving = false))
        assertFalse(CloudUploader.isRetryable(ProtocolException("expected 10 bytes but received 12"), reserving = false))
    }
}
