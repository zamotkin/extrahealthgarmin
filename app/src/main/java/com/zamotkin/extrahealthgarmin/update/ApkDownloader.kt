package com.zamotkin.extrahealthgarmin.update

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Downloads the APK of an [AppRelease] and verifies it against what the
 * GitHub API published for the asset (epic "Self-update from GitHub
 * Releases", R3). [DownloadResult.Verified] is the only result that carries
 * a file, and no file ever stays under the target name unless it matched
 * both the published size and the published SHA-256 digest.
 *
 * The protocol of one [download]:
 *  1. A target that already exists with exactly [AppRelease.apkSizeBytes]
 *     and the expected digest is [DownloadResult.Verified] without any
 *     network request - a re-check after a failed install must not download
 *     twice.
 *  2. Otherwise the APK is streamed into `target.tmp` (same directory,
 *     `.tmp` appended to the name) and then checked in this order: a 2xx
 *     status, a byte count equal to [AppRelease.apkSizeBytes], a digest
 *     equal to [AppRelease.sha256Hex] (compared with [MessageDigest.isEqual]).
 *  3. All three hold: the temporary file is renamed over the target. Any
 *     fails, or the transport dies: the matching [DownloadResult.Failed],
 *     and both the temporary and the existing target file are deleted.
 *
 * Never throws; a cancellation of the calling coroutine propagates (R7),
 * with the same clean-up.
 *
 * The constructor is internal because its [http] type is: a public
 * constructor cannot expose an internal parameter type.
 */
class ApkDownloader internal constructor(private val http: UpdateHttp) {

    sealed class DownloadResult {
        data class Verified(val file: File, val bytes: Long) : DownloadResult()
        data class Failed(val reason: DownloadFailure, val detail: String) : DownloadResult()
    }

    enum class DownloadFailure {
        /** A status outside 2xx. */
        HTTP,

        /** Transport failure (no connection, dropped midway), or a file that could not be read or moved. */
        NETWORK,

        /** The byte count differs from the published size. */
        SIZE_MISMATCH,

        /** The SHA-256 differs from the published digest. */
        DIGEST_MISMATCH
    }

    suspend fun download(release: AppRelease, target: File): DownloadResult {
        target.parentFile?.mkdirs()
        val verifiedBytes = verifiedBytesOnDisk(target, release)
        if (verifiedBytes != null) return DownloadResult.Verified(target, verifiedBytes)

        val temp = File(target.parentFile, target.name + TEMP_SUFFIX)
        var inPlace = false
        try {
            return downloadFresh(release, target, temp).also { inPlace = it is DownloadResult.Verified }
        } finally {
            temp.delete()
            if (!inPlace) target.delete()
        }
    }

    /**
     * Streams the APK into [temp], verifies it and moves it over [target].
     * Every failure that is not a cancellation - transport, file, an
     * unparsable URL - is a [DownloadFailure.NETWORK].
     */
    private suspend fun downloadFresh(release: AppRelease, target: File, temp: File): DownloadResult = try {
        val reply = http.download(release.apkUrl, temp)
        val rejection = firstRejection(release, reply, temp)
        if (rejection != null) {
            rejection
        } else {
            moveIntoPlace(temp, target)
            DownloadResult.Verified(target, reply.bytes)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DownloadResult.Failed(DownloadFailure.NETWORK, detail(e))
    }

    /** The first failing check - status, byte count, digest - in that order; null when the file is verified. */
    private fun firstRejection(
        release: AppRelease,
        reply: StreamedReply,
        temp: File
    ): DownloadResult.Failed? {
        if (reply.code !in HTTP_OK_RANGE) return DownloadResult.Failed(DownloadFailure.HTTP, "HTTP ${reply.code}")
        if (reply.bytes != release.apkSizeBytes) {
            return DownloadResult.Failed(
                DownloadFailure.SIZE_MISMATCH,
                "expected ${release.apkSizeBytes} bytes, received ${reply.bytes}"
            )
        }
        val expected = hexToBytes(release.sha256Hex)
        if (expected == null || !MessageDigest.isEqual(sha256(temp), expected)) {
            return DownloadResult.Failed(DownloadFailure.DIGEST_MISMATCH, "SHA-256 differs from the published digest")
        }
        return null
    }

    /** The size of [target] when it already is the verified APK, else null (absent, other size, other digest, unreadable). Never throws. */
    private fun verifiedBytesOnDisk(target: File, release: AppRelease): Long? {
        if (!target.isFile || target.length() != release.apkSizeBytes) return null
        val expected = hexToBytes(release.sha256Hex) ?: return null
        return try {
            if (MessageDigest.isEqual(sha256(target), expected)) target.length() else null
        } catch (e: Exception) {
            null
        }
    }

    private fun moveIntoPlace(temp: File, target: File) {
        if (!temp.renameTo(target)) throw IOException("could not move the verified download into place")
    }

    private fun detail(e: Exception): String = e.message ?: e.javaClass.simpleName

    /** SHA-256 of [file], read in chunks - the APK is never loaded into memory. */
    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    /** [hex] as bytes, or null when it is not an even number of hexadecimal characters. */
    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val high = hex[i * 2].digitToIntOrNull(HEX_RADIX) ?: return null
            val low = hex[i * 2 + 1].digitToIntOrNull(HEX_RADIX) ?: return null
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }

    private companion object {
        private const val TEMP_SUFFIX = ".tmp"
        private const val HASH_BUFFER_BYTES = 64 * 1024
        private const val HEX_RADIX = 16
        private val HTTP_OK_RANGE = 200..299
    }
}
