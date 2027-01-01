package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The production [UpdateHttp] over OkHttp. Both calls run on
 * [Dispatchers.IO] as plain blocking calls, exactly like the Garmin wire in
 * `garmin/GarminHttp`.
 *
 * The default client has no overall call timeout on purpose - a few
 * megabytes on a slow link may take minutes - and follows redirects, which
 * GitHub's download URL needs (github.com answers a 302 to a release-assets
 * host). It sets no `User-Agent` of its own: OkHttp's default stays, which
 * is generic and carries nothing about the user. No interceptor, no
 * logging: the callers log counts and codes.
 */
internal class OkHttpUpdateHttp(client: OkHttpClient = defaultClient()) : UpdateHttp {

    private val client: OkHttpClient = client

    override suspend fun get(url: String, headers: Map<String, String>): BufferedReply =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            client.newCall(request).execute().use { response ->
                BufferedReply(response.code, lowerCaseHeaders(response.headers), response.body?.string())
            }
        }

    override suspend fun download(url: String, target: File): StreamedReply =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    val body = response.body ?: return@use StreamedReply(response.code, 0L)
                    var written = 0L
                    target.outputStream().use { output ->
                        body.byteStream().use { input -> written = input.copyTo(output) }
                    }
                    StreamedReply(response.code, written)
                }
            } catch (e: IOException) {
                target.delete()
                throw e
            }
        }

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 20L
        private const val READ_TIMEOUT_SECONDS = 60L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // GitHub's download URL redirects HTTPS to HTTPS, which is still
            // followed; a redirect down to plain HTTP is not - the APK must
            // travel over HTTPS (epic R3, SU-1 review).
            .followSslRedirects(false)
            .build()

        private fun lowerCaseHeaders(headers: Headers): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for (name in headers.names()) {
                result[name.lowercase()] = headers[name] ?: continue
            }
            return result
        }
    }
}
