package com.zamotkin.extrahealthgarmin.update

/**
 * A semantic `MAJOR.MINOR.PATCH` version, compared numerically component by
 * component (3.10.0 is newer than 3.9.0) - the basis of the update decision
 * (epic "Self-update from GitHub Releases", R2): a release is offered only
 * when its tag parses into one of these and is strictly newer than the
 * running [com.zamotkin.extrahealthgarmin.BuildConfig.VERSION_NAME].
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {

    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    companion object {
        private const val PART_COUNT = 3
        private const val TAG_PREFIX = 'v'

        /**
         * Parses a release tag or a version name: the text is trimmed, one
         * leading `v`/`V` is dropped, and exactly three non-empty all-digit
         * (ASCII) parts that fit an [Int] are required. Anything else is
         * `null`: `v3.5`, `v3.5.0-beta.1`, `3.5.0.1`, `v-1.2.3`, a blank
         * text, `release-3.5.0`, an overflowing number.
         */
        fun parse(tag: String): AppVersion? {
            var text = tag.trim()
            if (text.firstOrNull()?.lowercaseChar() == TAG_PREFIX) text = text.substring(1)
            val parts = text.split('.')
            if (parts.size != PART_COUNT) return null
            val numbers = parts.map { part ->
                if (part.any { it !in '0'..'9' }) return null // also rejects an empty part
                part.toIntOrNull() ?: return null
            }
            return AppVersion(numbers[0], numbers[1], numbers[2])
        }
    }
}
