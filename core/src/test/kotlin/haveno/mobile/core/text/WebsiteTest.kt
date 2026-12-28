package haveno.mobile.core.text

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The English and the Chinese page of the website are separate files. This finds what was changed in only one of them. */
class WebsiteTest {
    private val english = File("../website/index.html").readText()
    private val chinese = File("../website/zh/index.html").readText()

    /** What [pattern] finds, without what has to differ: the way to the files, and the pictures in Chinese. */
    private fun String.all(pattern: String) = Regex(pattern, RegexOption.DOT_MATCHES_ALL).findAll(replace(Regex("<div class=\"toggle\".*?</div>"), ""))
        .map { it.groupValues[1].replace("../", "").replace("screenshots/zh/", "screenshots/") }.toList()

    private fun same(what: String, pattern: String) = assertEquals("$what differ between website/index.html and website/zh/index.html", english.all(pattern), chinese.all(pattern))

    @Test fun `both pages have the same sections`() = same("Sections, headings, paragraphs or lists", "<(section|h1|h2|h3|p|li|dt|dl|ul|ol|header|footer)[ >]")
    @Test fun `both pages have the same links`() = same("Links", " (?:href|id)=\"([^\"]*)\"")
    @Test fun `both pages have the same pictures`() = same("Pictures", "<img[^>]* src=\"([^\"]*)\"")
    @Test fun `both pages have the same fingerprint, address and commands`() = same("Contents of <code>", "<code>(.*?)</code>")
    @Test fun `both pages have the same sizes and versions`() { same("Sizes", "<dd>(.*?)</dd>"); same("Versions", "(\\d+\\.\\d+\\.\\d+)") }

    @Test fun `every picture exists`() {
        val folder = File("../website")
        for ((page, at) in listOf(english to folder, chinese to File(folder, "zh"))) for (picture in Regex("<img[^>]* src=\"([^\"]*)\"").findAll(page).map { it.groupValues[1] })
            // website/screenshots is a link to docs/screenshots
            assertEquals(picture, true, File(at, picture).canonicalFile.exists())
    }
}
