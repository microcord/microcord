package com.discord.restapi

import com.discord.utilities.analytics.AnalyticSuperProperties
import java.util.TimeZone
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/** Client identity every request carries, authenticated or not. */
object ClientMetadataInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain) = chain.proceed(
        chain.request().newBuilder()
            .header("User-Agent", AnalyticSuperProperties.USER_AGENT)
            .header("X-Super-Properties", AnalyticSuperProperties.superPropertiesStringBase64)
            .header("X-Discord-Timezone", TimeZone.getDefault().id)
            .build(),
    )
}

/**
 * For CDN and media fetches outside the API. RN's image and fetch stacks share one OkHttp factory
 * that sets the Discord User-Agent, so these carry it too — but not the super properties.
 */
val mediaHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", AnalyticSuperProperties.USER_AGENT).build())
        }
        .build()
}
