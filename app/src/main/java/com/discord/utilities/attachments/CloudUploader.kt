package com.discord.utilities.attachments

import android.content.ContentResolver
import com.discord.api.attachment.CloudAttachment
import com.discord.api.attachment.CreateAttachmentsBody
import com.discord.api.attachment.UploadAttachmentRequest
import com.discord.restapi.RestAPIInterface
import com.discord.restapi.utils.CountingRequestBody
import com.discord.utilities.rest.AttachmentRequestBody
import com.discord.utilities.rest.FileUpload
import com.discord.utilities.rest.RestAPI
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import retrofit2.HttpException
import rx.Observable
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.util.concurrent.TimeUnit

/**
 * Reference `lib/uploader/CloudUpload`.
 *
 * A file no longer travels inside the message. It is PUT to storage first and the message then
 * claims what landed there, so a large upload is a separate, retryable request rather than
 * something that makes the send itself enormous and all-or-nothing.
 */
object CloudUploader {

    /**
     * A file that reached storage and is waiting to be claimed.
     *
     * Only the storage-side name is kept: the message claims uploads by position, so nothing here
     * needs to carry the local file back to the caller.
     */
    data class StagedUpload(val uploadedFilename: String)

    private const val MAX_ATTEMPTS = 12

    /** One file is reserved per request, so its position in that batch is always the first. */
    private const val SLOT_REQUEST_INDEX = "0"
    private const val INITIAL_BACKOFF_MS = 500L
    private const val MAX_BACKOFF_MS = 30_000L

    /**
     * Presigned URLs are good for 24 hours; re-request well short of that so a slow queue cannot
     * reach the front holding a URL that has already lapsed.
     */
    private val URL_STALE_AFTER_MS = TimeUnit.HOURS.toMillis(12)

    /** Storage rejects the request rather than the upload, so retrying the same URL cannot help. */
    private val RETRYABLE_CLIENT_CODES = setOf(408, 429)

    /**
     * Reserves slots, uploads every file, and reports what the message should claim.
     *
     * The reservation is one request per file, matching the reference: batching them would mean a
     * single rejected file failing the whole set before any upload has been attempted.
     *
     * [onProgress] receives one [FileUpload] per file as its upload begins, so the composer can
     * show a live byte counter for each rather than only knowing the send is in flight.
     */
    fun stage(
        channelId: Long,
        resolver: ContentResolver,
        attachments: List<UploadAttachment>,
        nowMs: () -> Long = System::currentTimeMillis,
        onProgress: (FileUpload) -> Unit = {},
    ): Observable<List<StagedUpload>> {
        if (attachments.isEmpty()) return Observable.just(emptyList())
        val api = RestAPI.apiOrNull ?: return Observable.error(IllegalStateException("API unavailable"))
        return Observable.from(attachments)
            .concatMap { attachment -> stageOne(api, channelId, resolver, attachment, nowMs, onProgress) }
            .toList()
    }

    /**
     * Stages [attachments] and hands what landed to [send], releasing anything it never claimed.
     *
     * `settled` is what keeps the error and unsubscribe paths from each releasing the same files,
     * and keeps normal completion — which also unsubscribes — from deleting the very files the
     * request just claimed.
     */
    fun <T> stageAndSend(
        channelId: Long,
        resolver: ContentResolver,
        attachments: List<UploadAttachment>,
        onProgress: (FileUpload) -> Unit = {},
        send: (List<StagedUpload>) -> Observable<T>,
    ): Observable<T> {
        val staged = mutableListOf<String>()
        var settled = false
        fun release() {
            if (settled) return
            settled = true
            if (staged.isNotEmpty()) discard(staged)
        }
        return stage(channelId, resolver, attachments, onProgress = onProgress)
            .doOnNext { uploads -> staged += uploads.map { it.uploadedFilename } }
            .flatMap { uploads -> send(uploads) }
            .doOnNext { settled = true }
            .doOnError { release() }
            .doOnUnsubscribe { release() }
    }

    private fun stageOne(
        api: RestAPIInterface,
        channelId: Long,
        resolver: ContentResolver,
        attachment: UploadAttachment,
        nowMs: () -> Long,
        onProgress: (FileUpload) -> Unit,
    ): Observable<StagedUpload> = Observable.defer {
        // Held across attempts so a retry can reuse a slot that is still fresh, and request a new
        // one only once the old URL is too old to trust.
        var slot: CloudAttachment? = null
        var issuedAtMs = 0L
        var attempt = 0

        Observable.defer {
            val current = slot
            if (current != null && nowMs() - issuedAtMs < URL_STALE_AFTER_MS) {
                Observable.just(current)
            } else {
                reserve(api, channelId, attachment).doOnNext {
                    slot = it
                    issuedAtMs = nowMs()
                }
            }
        }
            .flatMap { reserved -> put(resolver, attachment, reserved, onProgress) }
            .retryWhen { failures ->
                failures.flatMap { error ->
                    attempt += 1
                    // No slot yet means the reservation itself failed, not the upload to it.
                    val reserving = slot == null
                    if (attempt >= MAX_ATTEMPTS || !isRetryable(error, reserving)) {
                        Observable.error(error)
                    } else {
                        // A URL that failed may simply have expired, so drop it and re-reserve.
                        if (!reserving && isExpiredUrl(error)) slot = null
                        Observable.timer(backoffMs(attempt), TimeUnit.MILLISECONDS)
                    }
                }
            }
            .map { StagedUpload(requireNotNull(slot).uploadFilename) }
    }

    private fun reserve(
        api: RestAPIInterface,
        channelId: Long,
        attachment: UploadAttachment,
    ): Observable<CloudAttachment> = api.createAttachments(
        channelId,
        CreateAttachmentsBody(
            listOf(
                UploadAttachmentRequest(
                    id = SLOT_REQUEST_INDEX,
                    filename = attachment.fileName,
                    fileSize = attachment.size,
                ),
            ),
        ),
    ).map { response ->
        response.attachments.firstOrNull()
            ?: throw IOException("No upload slot returned for ${attachment.fileName}")
    }

    private fun put(
        resolver: ContentResolver,
        attachment: UploadAttachment,
        slot: CloudAttachment,
        onProgress: (FileUpload) -> Unit,
    ): Observable<Unit> = Observable.defer {
        val client = RestAPI.cloudUploadOrNull
            ?: return@defer Observable.error<Unit>(IllegalStateException("Upload client unavailable"))
        val body = CountingRequestBody(
            AttachmentRequestBody(
                resolver,
                attachment.uri,
                attachment.size,
                attachment.mimeType.toMediaTypeOrNull(),
            ),
        )
        onProgress(
            FileUpload(
                name = attachment.fileName,
                contentLength = attachment.size,
                part = null,
                mimeType = attachment.mimeType,
                bytesWrittenObservable = body.bytesWrittenObservable,
            ),
        )
        client.put(slot.uploadUrl, body, null).map { response ->
            // Storage answers 200 or 201; anything else leaves nothing to claim. An HttpException,
            // not an IOException, so a refusal is judged by its code rather than retried as a
            // dropped connection.
            if (!response.isSuccessful) throw HttpException(response)
            Unit
        }
    }

    /**
     * A transport failure is worth another attempt; a refusal is not.
     *
     * Storage answering 4xx means it understood and declined, so repeating the same request would
     * only waste the user's data — except for the two codes that explicitly invite a retry.
     */
    internal fun isRetryable(error: Throwable, reserving: Boolean): Boolean = when (error) {
        is HttpException ->
            error.code() >= 500 || error.code() in RETRYABLE_CLIENT_CODES ||
                (!reserving && isExpiredUrl(error))
        is InterruptedIOException -> false
        // The local file is gone, or holds a different byte count than was reserved: sending the
        // same file again fails the same way.
        is FileNotFoundException, is ProtocolException -> false
        is IOException -> true
        else -> false
    }

    /**
     * Storage reports a lapsed signature as a plain refusal, so it is recognised by code.
     *
     * Only ever asked about the upload itself: the same codes from the reservation mean the
     * request was malformed, and retrying an unchanged malformed request never terminates.
     */
    private fun isExpiredUrl(error: Throwable): Boolean =
        error is HttpException && (error.code() == 403 || error.code() == 400)

    private fun backoffMs(attempt: Int): Long =
        (INITIAL_BACKOFF_MS shl (attempt - 1).coerceAtMost(6)).coerceAtMost(MAX_BACKOFF_MS)

    /** Releases slots the message never claimed, so an abandoned upload does not linger. */
    fun discard(uploadedFilenames: List<String>) {
        val api = RestAPI.apiOrNull ?: return
        uploadedFilenames.forEach { filename ->
            api.deleteAttachment(filename).subscribe({}, {})
        }
    }
}
