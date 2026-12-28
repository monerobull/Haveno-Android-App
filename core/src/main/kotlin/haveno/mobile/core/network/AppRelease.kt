package haveno.mobile.core.network

import haveno.mobile.core.text.tr
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Finds out which version of this app is the latest. */
object AppRelease {
    /**
     * The latest release of the [project] on GitHub, or null if it has none or is somewhere else. This follows the link of the project's page and not GitHub's
     * API, which answers only a few times per hour and address: over Tor many people share one.
     */
    suspend fun latest(http: OkHttpClient, project: String, github: String = "https://github.com"): HavenoVersion? = runInterruptible(Dispatchers.IO) {
        val url = "${project.trimEnd('/')}/releases/latest".toHttpUrlOrNull()?.takeIf { it.toString().startsWith("$github/") } ?: return@runInterruptible null
        http.newCall(Request.Builder().url(url).head().build()).execute().use { answer ->
            val path = answer.request.url.pathSegments
            val tag = path.indexOf("tag").takeIf { it >= 0 }?.let { path.getOrNull(it + 1) }
            if (tag == null && !answer.isSuccessful && answer.code != 404) throw IOException(tr("GitHub answered {0}", answer.code))
            tag?.let(HavenoVersion::ofRelease)
        }
    }
}
