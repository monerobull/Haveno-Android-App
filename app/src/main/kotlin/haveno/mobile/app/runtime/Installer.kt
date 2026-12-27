package haveno.mobile.app.runtime

import android.os.Build
import android.system.Os
import haveno.mobile.app.BuildConfig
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

/** A pinned download from network.properties. */
data class Artifact(val name: String, val url: String, val bytes: Long, val sha256: String) {
    companion object {
        private fun pick(name: String, entries: Array<String>): Artifact? = Build.SUPPORTED_64_BIT_ABIS.firstNotNullOfOrNull { abi ->
            entries.map { it.split('|') }.firstOrNull { it[0] == abi }
        }?.let { (_, url, bytes, sha) -> Artifact(name, url, bytes.toLong(), sha) }

        val daemon = pick("Haveno", BuildConfig.DAEMON)
        val rootfs = pick("Linux environment", BuildConfig.ROOTFS)
        val supported get() = daemon != null && rootfs != null
        val downloadBytes get() = (daemon?.bytes ?: 0) + (rootfs?.bytes ?: 0)
        /** Downloads plus the unpacked environment plus room for the wallet to grow. */
        const val SPACE_NEEDED = 1_600_000_000L
    }
}

class NotEnoughSpace : IOException("Not enough free storage. Haveno needs about 1.6 GB.")

/** Fetches and unpacks what the local node runs on. Interrupted downloads continue; nothing unverified is ever used. */
class Installer(private val root: File) {
    val rootfs = File(root, "rootfs")
    val home = File(root, "home")
    val tmp = File(root, "tmp")
    val daemonJar = File(home, "daemon/daemon.jar")
    private val downloads = File(root, "downloads")
    private val http by lazy { OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    private fun stamp(artifact: Artifact) = File(root, "installed-" + artifact.name.lowercase().replace(' ', '-'))
    private fun installed(artifact: Artifact, content: File) =
        content.exists() && stamp(artifact).run { exists() && readText() == artifact.sha256 }

    val complete: Boolean get() =
        Artifact.supported && installed(Artifact.rootfs!!, rootfs) && installed(Artifact.daemon!!, daemonJar)

    suspend fun install(onDownload: (what: String, done: Long, total: Long) -> Unit, onUnpack: () -> Unit) = withContext(Dispatchers.IO) {
        val daemon = Artifact.daemon
        val rootfsArtifact = Artifact.rootfs
        if (daemon == null || rootfsArtifact == null) throw IOException("This phone's processor is not supported. Haveno needs a 64-bit phone.")
        listOf(home, tmp, downloads, daemonJar.parentFile!!).forEach { it.mkdirs() }
        if (complete) return@withContext
        if (!installed(rootfsArtifact, rootfs) && root.usableSpace + downloaded() < Artifact.SPACE_NEEDED) throw NotEnoughSpace()

        val total = listOf(rootfsArtifact to rootfs, daemon to daemonJar).filter { !installed(it.first, it.second) }.sumOf { it.first.bytes }
        var before = 0L
        if (!installed(daemon, daemonJar)) {
            val file = download(daemon) { onDownload(daemon.name, it, total) }
            before = daemon.bytes
            stamp(daemon).delete()
            Files.move(file.toPath(), daemonJar.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            stamp(daemon).writeText(daemon.sha256)
        }
        if (!installed(rootfsArtifact, rootfs)) {
            val file = download(rootfsArtifact) { onDownload(rootfsArtifact.name, before + it, total) }
            onUnpack()
            val unpacked = File(root, "rootfs.new")
            deleteTree(unpacked)
            unpack(file, unpacked)
            stamp(rootfsArtifact).delete()
            deleteTree(rootfs)
            if (!unpacked.renameTo(rootfs)) throw IOException("Could not move the unpacked files into place")
            stamp(rootfsArtifact).writeText(rootfsArtifact.sha256)
            file.delete()
        }
    }

    private fun downloaded(): Long = downloads.listFiles()?.sumOf { it.length() } ?: 0

    private suspend fun download(artifact: Artifact, onProgress: (Long) -> Unit): File {
        val file = File(downloads, artifact.sha256)
        repeat(2) {
            fetchRest(artifact, file, onProgress)
            if (sha256(file) == artifact.sha256) return file
            file.delete() // damaged or not what was promised: once more from the start
        }
        throw IOException("The download of ${artifact.name} is not the expected file and was discarded")
    }

    private suspend fun fetchRest(artifact: Artifact, file: File, onProgress: (Long) -> Unit) {
        if (file.length() > artifact.bytes) file.delete()
        var have = file.length()
        onProgress(have)
        if (have == artifact.bytes) return
        val request = Request.Builder().url(artifact.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download server answered ${response.code}")
            if (response.code != 206) have = 0
            FileOutputStream(file, have > 0).use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    have += n
                    if (have > artifact.bytes) throw IOException("The download is larger than expected")
                    out.write(buffer, 0, n)
                    onProgress(have)
                }
                out.fd.sync()
            }
        }
        if (have != artifact.bytes) throw IOException("The download stopped early")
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
