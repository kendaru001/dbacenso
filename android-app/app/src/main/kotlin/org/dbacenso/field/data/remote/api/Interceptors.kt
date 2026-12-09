package org.dbacenso.field.data.remote.api

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import org.dbacenso.field.data.prefs.DeviceCredentialsStore

class BearerAuthInterceptor(
    private val credentialsStore: DeviceCredentialsStore,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.url.encodedPath.endsWith("/auth/register")) {
            return chain.proceed(original)
        }
        val base = credentialsStore.getBaseUrl().toHttpUrlOrNull()
        val sameOrigin = base != null &&
            original.url.scheme == base.scheme &&
            original.url.host.equals(base.host, ignoreCase = true) &&
            original.url.port == base.port
        if (!sameOrigin) {
            return chain.proceed(original)
        }
        val token = credentialsStore.getDeviceToken()
        val request = if (!token.isNullOrBlank()) {
            original.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            original
        }
        return chain.proceed(request)
    }
}

class GzipRequestInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val body = original.body
        val shouldCompress = body != null &&
            original.header("Content-Encoding") == null &&
            original.url.encodedPath.endsWith("/surveys/sync")

        if (!shouldCompress || body == null) {
            return chain.proceed(original)
        }

        val compressedRequest = original.newBuilder()
            .header("Content-Encoding", "gzip")
            .method(original.method, gzip(body))
            .build()
        return chain.proceed(compressedRequest)
    }

    private fun gzip(body: RequestBody): RequestBody = object : RequestBody() {
        override fun contentType(): MediaType? = body.contentType()
        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            val gzipSink = GzipSink(sink).buffer()
            body.writeTo(gzipSink)
            gzipSink.close()
        }
    }
}
