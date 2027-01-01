package com.zamotkin.extrahealthgarmin.update

import java.io.File

/**
 * HTTP seam of the self-update (epic "Self-update from GitHub Releases"):
 * one unauthenticated GET whose body is read into memory (the release
 * feed) and one GET streamed to disk (the APK). [OkHttpUpdateHttp] is the
 * production transport; tests inject an in-memory fake.
 *
 * Every request goes out without credentials and with the generic client
 * identification of the transport alone (R1).
 */
internal interface UpdateHttp {

    /** GET whose body is read into memory. Header names are lower-case. Throws IOException on transport failure. */
    suspend fun get(url: String, headers: Map<String, String>): BufferedReply

    /** GET streamed into [target]. Throws IOException on transport failure and leaves no partial [target] behind. */
    suspend fun download(url: String, target: File): StreamedReply
}

/** A fully-read HTTP reply. [body] is null only when the response carried no body at all. */
class BufferedReply(val code: Int, val headers: Map<String, String>, val body: String?)

/** A reply that was streamed to a file: the HTTP status and the number of bytes written. */
class StreamedReply(val code: Int, val bytes: Long)
