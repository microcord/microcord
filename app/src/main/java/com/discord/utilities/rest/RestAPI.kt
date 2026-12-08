package com.discord.utilities.rest

import com.discord.restapi.CaptchaInterceptor
import com.discord.restapi.ChannelReorderDiagnostics
import com.discord.restapi.ApplicationDirectoryAPI
import com.discord.restapi.EmbeddedActivitiesAPI
import com.discord.restapi.EmbeddedActivityOAuthAPI
import com.discord.restapi.MfaInterceptor
import com.discord.restapi.RestAPIBuilder
import com.discord.restapi.RestAPIInterface
import com.discord.restapi.ClientMetadataInterceptor
import okhttp3.CookieJar
import okhttp3.Interceptor

/**
 * Process-wide access point for the authenticated REST client.
 *
 * The reference exposes the same thing as `RestAPI.api`, and every screen that talks to the API
 * reads it from there rather than threading a client down through fragment arguments. The clients
 * are still owned and configured by the store graph; this object only publishes the normal
 * and null-serializing variants.
 *
 * `StoreStream` must call [install] once it has built its `RestAPIInterface`; until it does,
 * [apiOrNull] is `null` and callers degrade instead of crashing.
 */
object RestAPI {

    @Volatile
    private var installed: RestAPIInterface? = null

    @Volatile
    private var installedSerializeNulls: RestAPIInterface? = null

    @Volatile
    private var installedApplicationDirectory: ApplicationDirectoryAPI? = null

    @Volatile
    private var installedEmbeddedActivities: EmbeddedActivitiesAPI? = null

    @Volatile
    private var installedEmbeddedActivityOAuth: EmbeddedActivityOAuthAPI? = null

    @Volatile
    private var installedEmbeddedActivityOAuthToken: EmbeddedActivityOAuthAPI? = null

    @Volatile
    private var installedCloudUpload: RestAPIInterface.CloudUpload? = null

    @Volatile
    private var serializeNullsFactory: (() -> RestAPIInterface)? = null

    @Volatile
    private var applicationDirectoryFactory: (() -> ApplicationDirectoryAPI)? = null

    @Volatile
    private var embeddedActivitiesFactory: (() -> EmbeddedActivitiesAPI)? = null

    @Volatile
    private var embeddedActivityOAuthFactory: (() -> EmbeddedActivityOAuthAPI)? = null

    @Volatile
    private var embeddedActivityOAuthTokenFactory: (() -> EmbeddedActivityOAuthAPI)? = null

    @Volatile
    private var cloudUploadFactory: (() -> RestAPIInterface.CloudUpload)? = null

    /** Publishes the store graph's REST client. Safe to call more than once. */
    @JvmStatic
    fun install(api: RestAPIInterface, apiSerializeNulls: RestAPIInterface = api) {
        synchronized(this) {
            installed = api
            installedSerializeNulls = apiSerializeNulls
            serializeNullsFactory = null
        }
    }

    /**
     * Builds and publishes the primary authenticated REST client eagerly, and defers secondary
     * clients (`serializeNulls`, Activities, Application Directory, CloudUpload) until first use
     * so cold start does not construct seven Retrofit/OkHttp stacks on the main thread.
     */
    @JvmStatic
    fun install(builder: RestAPIBuilder, interceptors: List<Interceptor>): RestAPIInterface {
        // Both retry by re-running the chain below them, so each picks up fresh headers. MFA sits
        // outside captcha because its retry then carries the elevation through a captcha replay;
        // the other order re-prompts the user for a code the request already earned.
        val chain = listOf(MfaInterceptor(), CaptchaInterceptor()) + interceptors
        val defaultInterceptors = chain + ClientMetadataInterceptor
        val api = builder.build(
            RestAPIInterface::class.java,
            interceptors = defaultInterceptors,
            clientName = "main",
        )
        synchronized(this) {
            installed = api
            installedSerializeNulls = null
            installedApplicationDirectory = null
            installedEmbeddedActivities = null
            installedEmbeddedActivityOAuth = null
            installedEmbeddedActivityOAuthToken = null
            installedCloudUpload = null
            serializeNullsFactory = {
                builder.build(
                    RestAPIInterface::class.java,
                    serializeNulls = true,
                    interceptors = defaultInterceptors + ChannelReorderDiagnostics,
                    clientName = "serializeNulls",
                )
            }
            applicationDirectoryFactory = {
                builder.build(
                    ApplicationDirectoryAPI::class.java,
                    interceptors = defaultInterceptors,
                    clientName = "applicationDirectory",
                )
            }
            embeddedActivitiesFactory = {
                builder.build(
                    EmbeddedActivitiesAPI::class.java,
                    interceptors = defaultInterceptors,
                    clientName = "embeddedActivities",
                )
            }
            embeddedActivityOAuthFactory = {
                builder.build(
                    EmbeddedActivityOAuthAPI::class.java,
                    interceptors = defaultInterceptors,
                    clientName = "embeddedActivityOAuth",
                )
            }
            embeddedActivityOAuthTokenFactory = {
                builder.build(
                    EmbeddedActivityOAuthAPI::class.java,
                    interceptors = listOf(ClientMetadataInterceptor),
                    clientName = "embeddedActivityOAuthToken",
                    cookieJar = CookieJar.NO_COOKIES,
                )
            }
            // No auth chain: the presigned URL authenticates itself, and attaching the account token
            // would hand it to Google's storage bucket.
            cloudUploadFactory = {
                builder.build(
                    RestAPIInterface.CloudUpload::class.java,
                    interceptors = listOf(ClientMetadataInterceptor),
                    clientName = "cloudUpload",
                    cookieJar = CookieJar.NO_COOKIES,
                )
            }
        }
        return api
    }

    /** Drops the published client. Used by tests so one case cannot leak into the next. */
    @JvmStatic
    fun reset() {
        synchronized(this) {
            installed = null
            installedSerializeNulls = null
            installedApplicationDirectory = null
            installedEmbeddedActivities = null
            installedEmbeddedActivityOAuth = null
            installedEmbeddedActivityOAuthToken = null
            installedCloudUpload = null
            serializeNullsFactory = null
            applicationDirectoryFactory = null
            embeddedActivitiesFactory = null
            embeddedActivityOAuthFactory = null
            embeddedActivityOAuthTokenFactory = null
            cloudUploadFactory = null
        }
    }

    /** The unauthenticated client used to PUT a file to its presigned storage URL. */
    @JvmStatic
    val cloudUploadOrNull: RestAPIInterface.CloudUpload?
        get() = installedCloudUpload ?: synchronized(this) {
            installedCloudUpload ?: cloudUploadFactory?.invoke()?.also { installedCloudUpload = it }
        }

    /** The REST client, or `null` before the store graph has published one. */
    @JvmStatic
    val apiOrNull: RestAPIInterface?
        get() = installed

    /** The REST client. Only call from a surface that cannot be reached before login. */
    @JvmStatic
    val api: RestAPIInterface
        get() = checkNotNull(installed) {
            "RestAPI.install() has not been called; the store graph publishes the REST client."
        }

    /** The null-serializing client used by bodies with explicit JSON nulls. */
    @JvmStatic
    val apiSerializeNulls: RestAPIInterface
        get() = checkNotNull(
            installedSerializeNulls ?: synchronized(this) {
                installedSerializeNulls ?: serializeNullsFactory?.invoke()?.also { installedSerializeNulls = it }
            },
        ) {
            "RestAPI.install() has not been called; the store graph publishes the REST client."
        }

    @JvmStatic
    val applicationDirectoryApiOrNull: ApplicationDirectoryAPI?
        get() = installedApplicationDirectory ?: synchronized(this) {
            installedApplicationDirectory ?: applicationDirectoryFactory?.invoke()?.also { installedApplicationDirectory = it }
        }

    @JvmStatic
    val embeddedActivitiesApiOrNull: EmbeddedActivitiesAPI?
        get() = installedEmbeddedActivities ?: synchronized(this) {
            installedEmbeddedActivities ?: embeddedActivitiesFactory?.invoke()?.also { installedEmbeddedActivities = it }
        }

    @JvmStatic
    val embeddedActivityOAuthApiOrNull: EmbeddedActivityOAuthAPI?
        get() = installedEmbeddedActivityOAuth ?: synchronized(this) {
            installedEmbeddedActivityOAuth ?: embeddedActivityOAuthFactory?.invoke()?.also { installedEmbeddedActivityOAuth = it }
        }

    @JvmStatic
    val embeddedActivityOAuthTokenApiOrNull: EmbeddedActivityOAuthAPI?
        get() = installedEmbeddedActivityOAuthToken ?: synchronized(this) {
            installedEmbeddedActivityOAuthToken ?: embeddedActivityOAuthTokenFactory?.invoke()?.also { installedEmbeddedActivityOAuthToken = it }
        }
}
