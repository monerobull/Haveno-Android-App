package haveno.mobile.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import haveno.mobile.core.text.Words
import java.util.Locale

/** A language the app speaks. [tag] names its file with translations, [title] is what its speakers call it. */
enum class Language(val tag: String, val title: String) {
    English("en", "English"), Chinese("zh-Hans", "简体中文");

    val locale: Locale get() = if (this == Chinese) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH

    companion object {
        /** The one for a phone set to [locale]. Readers of traditional characters get English until there is a translation for them. */
        fun of(locale: Locale): Language = when {
            locale.language != "zh" -> English
            locale.script == "Hant" || locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO") -> English
            else -> Chinese
        }
    }
}

/** The language in use. Every page that shows a text or a date reads it from here, so all of them change at once when it does. */
object Tongue {
    private class Spoken(val language: Language, val dates: Locale, val words: Map<String, String>)
    private var spoken by mutableStateOf(Spoken(Language.English, Locale.getDefault(), emptyMap()))

    val now: Language get() = spoken.language
    /** How dates are written: the way of the phone, unless the user picked a language that the phone is not set to. */
    val dates: Locale get() = spoken.dates

    /** [chosen] is null if the user never picked one. */
    fun use(chosen: Language?, phone: Locale) {
        val language = chosen ?: Language.of(phone)
        val dates = if (chosen == null || phone.language == language.locale.language && Language.of(phone) == language) phone else language.locale
        spoken = Spoken(language, dates, if (language == spoken.language) spoken.words else Words.load(language.tag))
        Words.current = { spoken.words }
    }
}
