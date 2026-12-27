package haveno.mobile.core.network

/** Haveno versions like 1.16.0 or 1.2.3.1 by their numbers, so that 1.9 comes before 1.10. */
class HavenoVersion private constructor(private val parts: List<Int>) : Comparable<HavenoVersion> {
    override fun compareTo(other: HavenoVersion): Int =
        (0 until maxOf(parts.size, other.parts.size)).map { parts.getOrElse(it) { 0 }.compareTo(other.parts.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
    override fun equals(other: Any?) = other is HavenoVersion && compareTo(other) == 0
    override fun hashCode() = parts.dropLastWhile { it == 0 }.hashCode()
    override fun toString() = parts.joinToString(".")
    /** Whether [other] is this version or a smaller step after it: 1.16 covers 1.16.0 and 1.16.1. */
    fun covers(other: HavenoVersion) = parts.indices.all { parts[it] == other.parts.getOrElse(it) { 0 } }

    companion object {
        private val NUMBERS = Regex("\\d{1,6}(\\.\\d{1,6}){1,3}")
        fun parse(text: String): HavenoVersion? = text.takeIf { NUMBERS.matches(it) }?.let { v -> HavenoVersion(v.split('.').map { it.toInt() }) }
        /** Out of the name of a release, like v1.14.0-reto-release. */
        fun ofRelease(tag: String): HavenoVersion? = NUMBERS.find(tag)?.let { parse(it.value) }
    }
}

/**
 * Which Haveno versions work with this app. The list is kept in the app's own project, because whether a version works turns out only after the app
 * was released. It never says where a daemon comes from. One version per line:
 *
 *     1.16            1.16.0 and every 1.16.x
 *     1.17 needs 2    only for apps that speak interface 2 or newer
 *     !1.16.2         not this one, although 1.16 is approved
 */
class Approvals private constructor(private val rules: List<Rule>, private val interfaceNumber: Int) {
    private data class Rule(val version: HavenoVersion, val needs: Int, val blocked: Boolean)
    enum class Verdict { Works, NeedsApp, Unknown, Blocked }

    fun of(version: HavenoVersion): Verdict {
        val matching = rules.filter { it.version.covers(version) }
        return when {
            matching.any { it.blocked } -> Verdict.Blocked
            matching.isEmpty() -> Verdict.Unknown
            matching.any { it.needs <= interfaceNumber } -> Verdict.Works
            else -> Verdict.NeedsApp
        }
    }
    fun of(version: String) = HavenoVersion.parse(version)?.let(::of) ?: Verdict.Unknown

    companion object {
        private val LINE = Regex("(!?)\\s*([0-9.]+)(?:\\s+needs\\s+(\\d{1,6}))?")

        /** [supported] is the version the app was made for; it and its small steps always work, unless blocked. Null if the text is not such a list. */
        fun parse(text: String, supported: String, interfaceNumber: Int): Approvals? {
            val rules = text.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.map { line ->
                val (not, version, needs) = LINE.matchEntire(line)?.destructured ?: return null
                Rule(HavenoVersion.parse(version) ?: return null, needs.toIntOrNull() ?: 0, not.isNotEmpty())
            }
            val own = HavenoVersion.parse(supported.split('.').take(2).joinToString("."))!!
            return Approvals(rules + Rule(own, 0, false), interfaceNumber)
        }
    }
}
