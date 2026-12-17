package dev.kamidanji.moon.core.updater

/**
 * A strict `major.minor.patch` version. Pre-release and build suffixes are deliberately not accepted: Moon only
 * ships stable releases, so anything else is treated as invalid rather than guessed at.
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val pattern = Regex("""^v?(0|[1-9]\d{0,5})\.(0|[1-9]\d{0,5})\.(0|[1-9]\d{0,5})$""")

        /** Parses `1.2.3` or `v1.2.3`; returns null for anything else (leading zeros, suffixes, whitespace…). */
        fun parse(text: String): AppVersion? {
            val m = pattern.matchEntire(text) ?: return null
            val (a, b, c) = m.destructured
            return AppVersion(a.toInt(), b.toInt(), c.toInt())
        }
    }
}
