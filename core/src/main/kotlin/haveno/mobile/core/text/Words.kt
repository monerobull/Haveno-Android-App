package haveno.mobile.core.text

/**
 * The app's texts in the user's language. The code has the English text, which is also the key to its translation in `resources/haveno/lang`.
 * Whatever is not translated appears in English.
 */
object Words {
    /** English texts and what to show instead. The app replaces this with something that tells its pages when the language changes. */
    @Volatile var current: () -> Map<String, String> = { emptyMap() }

    /** The translations into [language], like "zh-Hans". Empty for English, which has no file. */
    fun load(language: String): Map<String, String> =
        Words::class.java.getResourceAsStream("/haveno/lang/$language.po")?.use { read(it.readBytes().decodeToString()) }.orEmpty()

    /** Reads a gettext file, the format translators and their programs know. Entries marked as unsure or without a translation are left out. */
    internal fun read(po: String): Map<String, String> = buildMap {
        for (entry in po.replace("\r", "").split(Regex("\n\\s*\n"))) {
            val lines = entry.lines()
            if (lines.any { it.startsWith("#,") && "fuzzy" in it }) continue
            val parts = mutableMapOf<String, StringBuilder>()
            var part: StringBuilder? = null
            for (line in lines) {
                val (keyword, text) = LINE.matchEntire(line.trim())?.destructured ?: continue
                if (keyword.isNotEmpty()) part = parts.getOrPut(keyword) { StringBuilder() }
                part?.append(ESCAPED.replace(text) { if (it.value == "\\n") "\n" else it.value.drop(1) })
            }
            val (key, translation) = listOf("msgid", "msgstr").map { parts[it]?.toString().orEmpty() }
            if (key.isNotEmpty() && translation.isNotEmpty()) put(key, translation)
        }
    }

    private val LINE = Regex("(msgid|msgstr|)\\s*\"(.*)\"")
    private val ESCAPED = Regex("\\\\.")
}

/** [text] in the user's language, with {0}, {1} and so on replaced by [values]. */
fun tr(text: String, vararg values: Any?): String = fill(Words.current()[text] ?: text, values.asList())

/** Marks a text that gets translated later, where it is shown. */
fun mark(text: String): String = text

/** Like [tr], but for texts that are kept for a while: turned into the user's language only when shown. */
fun say(text: String, vararg values: Any?): Say = Say(text, values.asList())

data class Say(private val text: String, private val values: List<Any?> = emptyList()) {
    operator fun plus(other: Say) = Say("{0}{1}", listOf(this, other))
    override fun toString() = fill(Words.current()[text] ?: text, values)
}

private val PLACE = Regex("\\{(\\d)\\}")
private fun fill(text: String, values: List<Any?>) = if (values.isEmpty()) text else PLACE.replace(text) { values.getOrNull(it.groupValues[1].toInt()).toString() }
