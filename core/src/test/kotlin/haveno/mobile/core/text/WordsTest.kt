package haveno.mobile.core.text

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WordsTest {
    private val sources = listOf("src/main/kotlin", "../app/src/main/kotlin").map(::File)
    private val translations = File("src/main/resources/haveno/lang").listFiles { file -> file.extension == "po" }!!.associate { it.nameWithoutExtension to it.readText() }

    /** Every text in the code that is meant for the user. */
    private val texts = sources.flatMap { it.walk() }.filter { it.extension == "kt" }.flatMap { file ->
        Regex("\\b(?:tr|say|mark)\\(\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(file.readText()).map { it.groupValues[1].replace("\\n", "\n").replace("\\\"", "\"").replace("\\$", "$") }
    }.toSet()

    private fun places(text: String) = Regex("\\{\\d\\}").findAll(text).map { it.value }.toSet()

    @After fun english() { Words.current = { emptyMap() } }

    @Test fun `every text is translated`() {
        assertTrue(texts.size > 900 && translations.isNotEmpty())
        for (language in translations.keys) assertEquals("Add these to $language.po", emptyList<String>(), texts.filter { it !in Words.load(language) })
    }

    /** Finds English in the code that nobody marked for translation. Lines that only write to the log are fine, and so are the texts in [notForUsers]. */
    @Test fun `no English text is left without tr`() {
        val notForUsers = setOf(
            "English", "Hant", "Haveno", "Range", "Unexpected path in archive: ", "[warn] Problem bootstrapping", "Restarting after restoring the backup", "Orbot",
            // thrown together with a kind that has its own text for the user
            "Not connected",
            // the answer of the daemon, only compared with
            "Incorrect password",
            // only for the log
            "Tor opened no port", "Tor cannot be started", "Tor did not start", "Tor does not answer",
        )
        val english = Regex("[A-Za-z]{2,}[,.?!:]? +[A-Za-z]{2,}|^[A-Z][a-z]{2,}[.?!…]?$")
        val found = File("../app/src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> !Regex("^\\s*(//|\\*|/\\*)|\\blog\\.add\\(|\\bLog\\.|\\berror\\(").containsMatchIn(line) }.flatMap { (at, line) ->
                Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(line).filter { !Regex("\\b(tr|say|mark)\\($").containsMatchIn(line.take(it.range.first)) }
                    .map { it.groupValues[1].replace(Regex("\\$\\{[^}]*\\}|\\$\\w+"), "") }
                    .filter { english.containsMatchIn(it) && it !in notForUsers }.map { "${file.name}:${at + 1} $it" }
            }
        }.toList()
        assertEquals("Put these into tr(), or into notForUsers", emptyList<String>(), found)
    }

    @Test fun `translations keep the places for values`() {
        for (language in translations.keys) assertEquals(language, emptyList<String>(), Words.load(language).filter { (text, translation) -> places(text) != places(translation) }.keys.toList())
    }

    @Test fun `texts that are gone from the code are gone from the translations`() {
        for ((language, po) in translations) {
            val inCode = po.split("\n\n").filter { "#. Not in the code." !in it }.joinToString("\n\n")
            assertEquals("Remove these from $language.po", emptyList<String>(), Words.read(inCode).keys.filter { it !in texts })
        }
    }

    @Test fun `no text is translated twice`() {
        for ((language, po) in translations) {
            val keys = Regex("^msgid \"(.+)\"$", RegexOption.MULTILINE).findAll(po).map { it.groupValues[1] }.toList()
            assertEquals(language, emptyList<String>(), keys.groupBy { it }.filter { it.value.size > 1 }.keys.toList())
        }
    }

    @Test fun `reads what translation programs write`() {
        val words = Words.read("""
            |msgid ""
            |msgstr "Language: xx\n"
            |
            |#: Some.kt
            |msgid "One \"quoted\"\n"
            |"and longer"
            |msgstr ""
            |"Eins "
            |"\\ zwei"
            |
            |#, fuzzy
            |msgid "Unsure"
            |msgstr "Unsicher"
            |
            |msgid "Open"
            |msgstr ""
        """.trimMargin().replace("\n", "\r\n"))
        assertEquals(mapOf("One \"quoted\"\nand longer" to "Eins \\ zwei"), words)
    }

    @Test fun `fills in values`() {
        Words.current = { mapOf("{0} by {1}" to "{1}: {0}") }
        assertEquals("SEPA: 5 {1} EUR", tr("{0} by {1}", "5 {1} EUR", "SEPA"))
        assertEquals("not known 3", tr("not known {0}", 3))
        assertEquals("a {0} that stays", tr("a {0} that stays"))
    }

    @Test fun `kept texts follow the language`() {
        val kept = say("Connecting to {0}", "Tor") + say(". Wait")
        assertEquals("Connecting to Tor. Wait", "$kept")
        Words.current = { mapOf("Connecting to {0}" to "正在连接 {0}", ". Wait" to "。请稍候") }
        assertEquals("正在连接 Tor。请稍候", "$kept")
        assertEquals(say("a", 1), say("a", 1))
    }
}
