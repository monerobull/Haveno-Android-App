package haveno.mobile.app.runtime

import android.os.Build
import android.system.Os
import haveno.mobile.app.BuildConfig
import haveno.mobile.core.network.DaemonJar
import haveno.mobile.core.network.Download
import haveno.mobile.core.network.Network
import haveno.mobile.core.text.tr
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

/** Something the node needs to run. */
data class Artifact(val name: String, val file: Download) {
    /** Tells this file from every other one, also from its own newer versions. */
    val id get() = file.sha256 ?: ("unchecked " + file.url)

    companion object {
        /** What the daemon calls processors like the one in this phone. Null if there is no daemon for it. */
        val abi: String? = Build.SUPPORTED_64_BIT_ABIS.firstOrNull { it in Network.ABIS }
        val rootfs: Artifact? = BuildConfig.ROOTFS.map { it.split('|') }.firstOrNull { it[0] == abi }?.let { (_, url, bytes, sha) -> Artifact(tr("Linux environment"), Download(url, bytes.toLong(), sha)) }
        val supported get() = abi != null
        /** Downloads plus the unpacked environment plus room for the wallet to grow. */
        private const val SPACE_FIRST = 1_600_000_000L
        /** For another network: its daemon and its wallet. */
        private const val SPACE_NEXT = 600_000_000L
        fun space(first: Boolean) = if (first) SPACE_FIRST else SPACE_NEXT
        fun spaceText(first: Boolean) = if (first) "1.6 GB" else "600 MB"
    }
}

class NotEnoughSpace(first: Boolean) : IOException(tr("Not enough free storage. Haveno needs about {0}.", Artifact.spaceText(first)))

/**
 * Fetches and unpacks what the local node runs on. Interrupted downloads continue; nothing unverified is ever used.
 * The Linux environment in [shared] is the same for all networks. The daemon and its data are in [own], which no other network uses.
 */
class Installer(private val shared: File, private val own: File, private val network: Network) {
    val rootfs = File(shared, "rootfs")
    val home = File(own, "home")
    val tmp = File(shared, "tmp")
    val daemonJar = File(home, "daemon/daemon.jar")
    private val downloads = File(shared, "downloads")
    private val http by lazy { OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }
    private val daemonArtifact = network.daemon[Artifact.abi]?.let { Artifact("Haveno", it) }

    private val daemonStamp = File(own, "installed-haveno")
    private val rootfsStamp = File(shared, "installed-linux-environment")
    private fun installed(artifact: Artifact, content: File, stamp: File) = content.exists() && stamp.exists() && stamp.readText() == artifact.id
    private val haveDaemon get() = daemonArtifact != null && installed(daemonArtifact, daemonJar, daemonStamp)
    private val haveRootfs get() = Artifact.rootfs != null && installed(Artifact.rootfs, rootfs, rootfsStamp)

    private fun missing() = listOfNotNull(daemonArtifact.takeIf { !haveDaemon }, Artifact.rootfs.takeIf { !haveRootfs })
    /** What still has to be loaded for this network. */
    val downloadBytes: Long get() = missing().sumOf { it.file.bytes }
    /** Whether nothing was set up on this phone yet, for any network. */
    val first: Boolean get() = !haveRootfs

    suspend fun install(onDownload: (what: String, done: Long, total: Long) -> Unit, onUnpack: () -> Unit) = withContext(Dispatchers.IO) {
        val daemon = daemonArtifact
        val rootfsArtifact = Artifact.rootfs
        if (daemon == null || rootfsArtifact == null) throw IOException(tr("This phone's processor is not supported. Haveno needs a 64-bit phone."))
        listOf(home, tmp, downloads, daemonJar.parentFile!!).forEach { it.mkdirs() }
        if (haveDaemon && haveRootfs) return@withContext
        val begun = missing().sumOf { partial(it).length() }
        if ((!haveRootfs || !daemonJar.exists()) && shared.usableSpace + begun < Artifact.space(first)) throw NotEnoughSpace(first)

        val total = downloadBytes
        var before = 0L
        if (!haveDaemon) {
            val file = download(daemon) { onDownload(daemon.name, it, total) }
            before = daemon.file.bytes
            daemonStamp.delete()
            Files.move(file.toPath(), daemonJar.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            daemonStamp.writeText(daemon.id)
        }
        if (!haveRootfs) {
            val file = download(rootfsArtifact) { onDownload(rootfsArtifact.name, before + it, total) }
            onUnpack()
            val unpacked = File(shared, "rootfs.new")
            deleteTree(unpacked)
            unpack(file, unpacked)
            rootfsStamp.delete()
            deleteTree(rootfs)
            if (!unpacked.renameTo(rootfs)) throw IOException(tr("Could not move the unpacked files into place"))
            rootfsStamp.writeText(rootfsArtifact.id)
            file.delete()
        }
    }

    /** Loads the daemon, while an older one may still be running. [install] then finds it. Returns the network with the checksum of what was loaded. */
    suspend fun prepare(onDownload: (done: Long, total: Long) -> Unit): Network = withContext(Dispatchers.IO) {
        val daemon = daemonArtifact ?: throw IOException(tr("This phone's processor is not supported."))
        downloads.mkdirs()
        if (shared.usableSpace + partial(daemon).length() < daemon.file.bytes + 200_000_000) throw IOException(tr("Not enough free storage for the download."))
        val file = download(daemon) { onDownload(it, daemon.file.bytes) }
        // The checksum alone does not say that this is the version that was offered, and not an older one that was signed as well.
        if (!isAsAdded(file)) { file.delete(); throw IOException(tr("The download is not the version that was offered, and was discarded.")) }
        if (daemon.file.sha256 != null) return@withContext network
        val sha = sha256(file)
        Files.move(file.toPath(), File(downloads, sha).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        network.copy(daemon = network.daemon + (Artifact.abi!! to daemon.file.copy(sha256 = sha)))
    }

    private fun partial(artifact: Artifact) = File(downloads, artifact.file.sha256 ?: "unchecked-${network.id}")

    private suspend fun download(artifact: Artifact, onProgress: (Long) -> Unit): File {
        val file = partial(artifact)
        repeat(2) {
            // without a checksum nobody would notice that the rest comes from another file
            if (artifact.file.sha256 == null) file.delete()
            fetchRest(artifact.file, file, onProgress)
            if (artifact.file.sha256?.let { sha256(file) == it } ?: isAsAdded(file)) return file
            file.delete() // damaged or not what was promised: once more from the start
        }
        throw IOException(if (artifact.file.sha256 != null) tr("The download of {0} is not the expected file and was discarded", artifact.name)
            else tr("The daemon behind the link of {0} has changed since you added it. Enter the link again under More, Network.", network.name))
    }

    /** For a daemon without a checksum: whether it still says the same about its network as when the user added it. */
    private fun isAsAdded(file: File): Boolean = try {
        java.util.zip.ZipFile(file).use { zip -> DaemonJar.read { name -> zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } } } } ==
            DaemonJar(network.version, network.ownName, network.test, network.traditional, network.crypto)
    } catch (_: IOException) { false }

    private suspend fun fetchRest(artifact: Download, file: File, onProgress: (Long) -> Unit) {
        if (file.length() > artifact.bytes) file.delete()
        var have = file.length()
        onProgress(have)
        if (have == artifact.bytes) return
        val request = Request.Builder().url(artifact.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException(tr("Download server answered {0}", response.code))
            if (response.code != 206) have = 0
            FileOutputStream(file, have > 0).use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    have += n
                    if (have > artifact.bytes) throw IOException(tr("The download is larger than expected"))
                    out.write(buffer, 0, n)
                    onProgress(have)
                }
                out.fd.sync()
            }
        }
        if (have != artifact.bytes) throw IOException(tr("The download stopped early"))
    }

    private suspend fun unpack(archive: File, target: File) {
        target.mkdirs()
        val base = target.toPath().toAbsolutePath().normalize()
        fun inside(name: String): Path = base.resolve(name.trimStart('/')).normalize().also {
            if (!it.startsWith(base)) throw IOException("Unexpected path in archive: $name")
        }
        val directories = mutableListOf<Pair<Path, Int>>()
        TarArchiveInputStream(GZIPInputStream(BufferedInputStream(archive.inputStream(), 1 shl 16), 1 shl 16)).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                val path = inside(entry.name)
                if (path == base) continue
                val mode = entry.mode and 0b111_111_111
                when {
                    entry.isDirectory -> { Files.createDirectories(path); directories += path to mode }
                    entry.isSymbolicLink -> { Files.createDirectories(path.parent); Os.symlink(entry.linkName, path.toString()) }
                    // apps may not create hard links on Android
                    entry.isLink -> { Files.createDirectories(path.parent); Files.copy(inside(entry.linkName), path); Os.chmod(path.toString(), mode or OWNER_RW) }
                    entry.isFile -> {
                        Files.createDirectories(path.parent)
                        Files.newOutputStream(path).use { tar.copyTo(it, 1 shl 16) }
                        Os.chmod(path.toString(), mode or OWNER_RW)
                    }
                }
            }
        }
        // last, so a read-only directory does not stop its own contents from being written; always usable by us
        directories.asReversed().forEach { (path, mode) -> Os.chmod(path.toString(), mode or OWNER_RWX) }
    }

    companion object {
        private const val OWNER_RW = 0b110_000_000
        private const val OWNER_RWX = 0b111_000_000

        private suspend fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** Never follows links, unlike File.deleteRecursively, because the environment is full of absolute ones. */
        fun deleteTree(directory: File) {
            if (!Files.exists(directory.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
            Files.walkFileTree(directory.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult { Files.delete(file); return FileVisitResult.CONTINUE }
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult { exc?.let { throw it }; Files.delete(dir); return FileVisitResult.CONTINUE }
            })
        }
    }
}
