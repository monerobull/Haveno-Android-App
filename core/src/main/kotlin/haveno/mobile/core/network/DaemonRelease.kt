package haveno.mobile.core.network

import haveno.mobile.core.text.tr
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.apache.commons.compress.archivers.zip.ZipFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Something is wrong with the link, in words for the user. */
class BadLink(message: String) : IOException(message)

/** What there is to say about newer releases of a network. [version] is the number of the release. */
sealed interface Update {
    /** What runs is the latest. */
    data object None : Update
    /** [network] is the same one with the new daemon. */
    data class Ready(val network: Network) : Update { val version get() = network.release }
    /** Nobody has tried it with this app yet. */
    data class Unchecked(val version: String) : Update
    /** Works only with a newer version of this app. */
    data class NeedsApp(val version: String) : Update
}

/**
 * Turns the link to a network's daemon into a [Network], and finds newer daemons for one. A link may lead to a project or a release on GitHub, to a
 * folder on a web server with the files Haveno releases have, or to the daemon itself. Only the few parts of the daemon that describe the network get loaded.
 */
class DaemonRelease(
    private val http: OkHttpClient, private val abi: String, private val approvals: Approvals,
    private val github: String = "https://github.com", private val api: String = "https://api.github.com",
) {
    private val jar = JARS.getValue(abi)

    /** With [key], the release has to be signed with it. */
    suspend fun look(link: String, id: String, key: String? = null): Network = runInterruptible(Dispatchers.IO) {
        val text = link.trim()
        val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: throw BadLink(tr("That is not a valid link."))
        if (!url.isHttps && "http://" !in github) throw BadLink(tr("Use a link that starts with https://"))
        val file = locate(url)
        val onGitHub = project(file)
        if (key != null && onGitHub == null) throw BadLink(tr("Signatures can only be checked for releases on GitHub."))
        val size = size(file)
        val daemon = inspect(file, size)
        when (approvals.of(daemon.version)) {
            Approvals.Verdict.Works -> {}
            Approvals.Verdict.NeedsApp -> throw BadLink(tr("This network runs Haveno {0}, which needs a newer version of this app.", daemon.version))
            else -> throw BadLink(tr("This network runs Haveno {0}, which does not work with this app or was not checked yet. Trades could break, so it cannot be added.", daemon.version))
        }
        val tag = onGitHub?.let { file.pathSegments[4] }
        val signed = if (key != null) signedHashes(release(onGitHub!!, tag!!), key) else null
        // GitHub knows the checksums of its files, unless it is asked too often. Then the content is checked after loading.
        val sha = signed?.of(jar) ?: tag?.let { try { asset(release(onGitHub, it), jar)?.sha256 } catch (_: IOException) { null } }
        Network(id, daemon.dataName, daemon.test, daemon.dataName, daemon.traditional, daemon.crypto, daemon.version, mapOf(abi to Download(file.toString(), size, sha)),
            link = text, release = tag?.let(HavenoVersion::ofRelease)?.toString() ?: daemon.version, signed = signed?.signed, key = key)
    }

    /** Looks for the newest release that works with this app. Throws if that could not be found out, or if something is wrong with the release. */
    suspend fun update(network: Network): Update = runInterruptible(Dispatchers.IO) {
        val current = HavenoVersion.parse(network.release) ?: return@runInterruptible Update.None
        val project = network.daemon[abi]?.url?.toHttpUrlOrNull()?.let(::project) ?: return@runInterruptible updateFromLink(network)
        val newer = releases(project).mapNotNull { release -> HavenoVersion.ofRelease(release.tag)?.takeIf { it > current }?.let { it to release } }.sortedByDescending { it.first }
        // a release without a daemon for phones, like one for the desktop only, is none for us
        val usable = newer.filter { asset(it.second, jar) != null }
        val (version, release) = usable.firstOrNull { approvals.of(it.first) == Approvals.Verdict.Works } ?: return@runInterruptible usable.filter { approvals.of(it.first) != Approvals.Verdict.Blocked }.let { open ->
            open.firstOrNull { approvals.of(it.first) == Approvals.Verdict.NeedsApp }?.let { Update.NeedsApp(it.first.toString()) } ?: open.firstOrNull()?.let { Update.Unchecked(it.first.toString()) } ?: Update.None
        }
        val asset = asset(release, jar)!!
        val signed = network.key?.let { signedHashes(release, it) }
        val sha = signed?.of(jar) ?: asset.sha256 ?: throw BadLink(tr("GitHub gives no checksum for version {0}.", version))
        val url = asset.url.toHttpUrlOrNull() ?: throw BadLink(tr("GitHub gives no address for version {0}.", version))
        next(network, version, url, asset.size, sha, signed?.signed)
    }

    /** On other servers there is only what the link leads to now. */
    private fun updateFromLink(network: Network): Update {
        val url = network.daemon[abi]?.url?.toHttpUrlOrNull() ?: return Update.None
        val size = size(url)
        val version = HavenoVersion.parse(inspect(url, size).version) ?: return Update.None
        if (version <= HavenoVersion.parse(network.release)!!) return Update.None
        return when (approvals.of(version)) {
            Approvals.Verdict.Works -> next(network, version, url, size, null, null)
            Approvals.Verdict.NeedsApp -> Update.NeedsApp(version.toString())
            Approvals.Verdict.Unknown -> Update.Unchecked(version.toString())
            Approvals.Verdict.Blocked -> Update.None
        }
    }

    private fun next(network: Network, version: HavenoVersion, url: HttpUrl, size: Long, sha: String?, signed: Long?): Update {
        val daemon = inspect(url, size)
        // The name of a release is not signed. What counts is inside: not older, and if it calls itself the same, then signed later.
        val inside = HavenoVersion.parse(daemon.version) ?: throw BadLink(tr("The daemon does not say its version."))
        val before = HavenoVersion.parse(network.version)
        val older = before == null || inside < before || network.signed != null && (signed == null || signed <= network.signed)
        if (older) throw BadLink(tr("Release {0} contains an older daemon than the one you have. The app does not go back.", version))
        if (daemon.dataName != network.ownName || daemon.test != network.test) throw BadLink(tr("Release {0} is for another network, so your wallet would not open with it.", version))
        return when (approvals.of(inside)) {
            Approvals.Verdict.Works -> Update.Ready(network.copy(version = daemon.version, release = version.toString(), traditional = daemon.traditional, crypto = daemon.crypto,
                daemon = mapOf(abi to Download(url.toString(), size, sha)), signed = signed))
            Approvals.Verdict.NeedsApp -> Update.NeedsApp(version.toString())
            else -> Update.Unchecked(version.toString())
        }
    }

    private fun inspect(file: HttpUrl, size: Long): DaemonJar {
        val remote = RemoteFile(http, file, size)
        return try {
            // the headers in front of each of the 33,000 files repeat what the directory at the end says
            ZipFile.builder().setSeekableByteChannel(remote).setIgnoreLocalFileHeader(true).get().use { zip ->
                DaemonJar.read { name -> zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } } }
            }
        } catch (e: BadLink) {
            throw e
        } catch (_: Exception) {
            throw remote.failure ?: BadLink(tr("The link does not lead to a Haveno daemon."))
        }
    }

    private class Asset(val name: String, val url: String, val size: Long, val sha256: String?)
    private class Release(val tag: String, val assets: List<Asset>)

    private fun asset(release: Release, name: String) = release.assets.firstOrNull { it.name == name }

    private fun signedHashes(release: Release, key: String): SignedHashes {
        val signature = release.assets.singleOrNull { it.name.endsWith(".hashes.sig") } ?: throw BadLink(tr("Release {0} is not signed.", release.tag))
        val list = asset(release, signature.name.removeSuffix(".sig")) ?: throw BadLink(tr("Release {0} is not signed.", release.tag))
        fun load(asset: Asset): ByteArray {
            if (asset.size > 100_000) throw BadLink(tr("The signature of release {0} is not what the app expects.", release.tag))
            return get(asset.url.toHttpUrlOrNull() ?: throw BadLink(tr("Release {0} is not signed.", release.tag))).use { answer ->
                if (!answer.isSuccessful) throw IOException(tr("The server answered {0}", answer.code))
                answer.body.source().run { request(100_001); buffer.readByteArray() }
            }
        }
        return SignedHashes.verify(load(list), load(signature), key)
    }

    private fun release(project: String, tag: String): Release = ask("$api/repos/$project/releases/tags".toHttpUrlOrNull()!!.newBuilder().addPathSegment(tag).build()) { read(JSONObject(it)) }

    private fun releases(project: String): List<Release> = ask("$api/repos/$project/releases?per_page=6".toHttpUrlOrNull()!!) { text ->
        val all = JSONArray(text)
        (0 until all.length()).map(all::getJSONObject).filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }.map(::read)
    }

    private fun <T> ask(url: HttpUrl, read: (String) -> T): T = get(url).use { answer ->
        if (answer.code == 403 || answer.code == 429) throw IOException(tr("GitHub was asked too often from your internet connection. Try again later."))
        if (!answer.isSuccessful) throw IOException(tr("GitHub answered {0}", answer.code))
        try { read(answer.body.string()) } catch (_: JSONException) { throw IOException(tr("GitHub answered something unexpected")) }
    }

    private fun read(release: JSONObject): Release {
        val assets = release.getJSONArray("assets")
        return Release(release.getString("tag_name"), (0 until assets.length()).map(assets::getJSONObject).map { asset ->
            val sha = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.substringAfter(':')?.lowercase()?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            Asset(asset.getString("name"), asset.getString("browser_download_url"), asset.getLong("size"), sha)
        })
    }

    /** "owner/project" of a file in a release on GitHub. */
    private fun project(file: HttpUrl): String? = file.pathSegments.takeIf { file.toString().startsWith("$github/") && it.size == 6 && it[2] == "releases" && it[3] == "download" }?.let { "${it[0]}/${it[1]}" }

    /** The address of the daemon for this phone. */
    private fun locate(url: HttpUrl): HttpUrl {
        val path = url.pathSegments.filter { it.isNotEmpty() }
        val base = url.newBuilder().query(null).fragment(null)
        if ("${url.scheme}://${url.host.removePrefix("www.")}" == github || url.toString().startsWith("$github/")) {
            if (path.size < 2) throw BadLink(tr("Copy the link of the project or of its release page."))
            val project = "$github/${path[0]}/${path[1].removeSuffix(".git")}"
            val named = path.drop(2)
            val tag = when {
                named.size >= 3 && named[0] == "releases" && named[1] in setOf("tag", "download") -> named[2]
                named.isEmpty() || named == listOf("releases") || named == listOf("releases", "latest") -> latest(project)
                else -> throw BadLink(tr("Copy the link of the project or of its release page."))
            }
            return "$project/releases/download".toHttpUrlOrNull()!!.newBuilder().addPathSegment(tag).addPathSegment(jar).build()
        }
        val last = path.lastOrNull().orEmpty()
        // a file with a name of its own can only be taken at its word
        if (last.endsWith(".jar") && last !in JARS.values) return url.newBuilder().fragment(null).build()
        return base.encodedPath("/").apply { (if (last in JARS.values) path.dropLast(1) else path).forEach(::addPathSegment) }.addPathSegment(jar).build()
    }

    private fun latest(project: String): String = get("$project/releases/latest".toHttpUrlOrNull()!!).use { answer ->
        val path = answer.request.url.pathSegments
        path.indexOf("tag").takeIf { answer.isSuccessful && it >= 0 }?.let { path.getOrNull(it + 1) } ?: throw BadLink(tr("This project has no release."))
    }

    private fun size(file: HttpUrl): Long = get(file, "bytes=0-0").use { answer ->
        when {
            answer.code == 404 && file.pathSegments.last() in JARS.values -> throw BadLink(tr("There is no {0} at this link. The network has to offer its daemon for phones.", file.pathSegments.last()))
            answer.code == 404 -> throw BadLink(tr("There is nothing at this link."))
            !answer.isSuccessful -> throw BadLink(tr("The server answered {0}.", answer.code))
            answer.code != 206 -> throw BadLink(tr("This server cannot send parts of a file, which the app needs to look into the daemon."))
            else -> answer.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw BadLink(tr("The server does not say how large the daemon is."))
        }
    }

    private fun get(url: HttpUrl, range: String? = null): Response =
        http.newCall(Request.Builder().url(url).apply { if (range != null) header("Range", range) }.build()).execute()

    companion object {
        val JARS = mapOf("arm64-v8a" to "daemon-linux-aarch64.jar", "x86_64" to "daemon-linux-x86_64.jar")
    }
}

/** A file on a web server that gets loaded in blocks, and only where it is read. */
private class RemoteFile(private val http: OkHttpClient, private val url: HttpUrl, private val size: Long) : SeekableByteChannel {
    private var at = 0L
    private var open = true
    private var direct: HttpUrl? = null
    /** Tells a broken connection from a broken file. */
    var failure: IOException? = null
        private set
    private val blocks = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > 6
    }

    override fun read(target: ByteBuffer): Int {
        if (at >= size) return -1
        val number = at / BLOCK
        val block = blocks[number] ?: loadTwice(number).also { blocks[number] = it }
        val from = (at % BLOCK).toInt()
        val n = minOf(target.remaining(), block.size - from)
        target.put(block, from, n)
        at += n
        return n
    }

    /** Mobile connections break now and then, and one lost part would mean starting over. */
    private fun loadTwice(number: Long): ByteArray = try { load(number) } catch (_: IOException) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        try { load(number) } catch (e: IOException) { failure = e; throw e }
    }

    private fun load(number: Long): ByteArray {
        val start = number * BLOCK
        val end = minOf(start + BLOCK, size) - 1
        // GitHub sends every request on to another server; the next one goes there directly
        val from = direct ?: url
        direct = null
        return http.newCall(Request.Builder().url(from).header("Range", "bytes=$start-$end").build()).execute().use { answer ->
            if (answer.code != 206) throw IOException(tr("The server answered {0}", answer.code))
            answer.body.bytes().also { if (it.size.toLong() != end - start + 1) throw IOException(tr("The server sent too little")); direct = answer.request.url }
        }
    }

    override fun position() = at
    override fun position(new: Long) = apply { at = new }
    override fun size() = size
    override fun isOpen() = open
    override fun close() { open = false; blocks.clear() }
    override fun write(source: ByteBuffer) = throw NonWritableChannelException()
    override fun truncate(size: Long) = throw NonWritableChannelException()

    private companion object { const val BLOCK = 1L shl 19 }
}
