package haveno.mobile.app.runtime

import android.os.Process as AndroidProcess
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Runs Linux programs inside the unpacked environment. Android apps may not execute files from their data directory;
 * proot, which ships with the app's native libraries, loads them itself.
 */
class Proot(private val nativeDir: File, private val installer: Installer) {

    fun start(vararg command: String): Process = ProcessBuilder(
        listOf(
            File(nativeDir, "libprootwrapper.so").path, "-R", installer.rootfs.path, "--kill-on-exit", "--link2symlink", "-0",
            "-b", "${installer.tmp.path}:/tmp", "-b", "${installer.home.path}:/home",
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/apex:/apex", "-b", "/system",
            "-w", "/home",
        ) + command,
    ).redirectErrorStream(true).apply {
        environment().apply {
            put("TMPDIR", installer.tmp.path)
            put("PROOT_TMP_DIR", installer.tmp.path)
            put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            put("HOME", "/root")
            put("LC_ALL", "C.UTF-8")
            put("LANG", "C.UTF-8")
        }
    }.start()

    companion object {
        /** Names of processes this app started, also those from an earlier life of the app. */
        fun running(): Map<Int, String> = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
            val pid = dir.name.toIntOrNull()?.takeIf { it != AndroidProcess.myPid() } ?: return@mapNotNull null
            val mine = runCatching { Os.stat(dir.path).st_uid == AndroidProcess.myUid() }.getOrDefault(false)
            if (mine) pid to runCatching { File(dir, "comm").readText().trim() }.getOrDefault("") else null
        }.toMap()

        fun kill(pids: Collection<Int>) = pids.forEach { runCatching { Os.kill(it, OsConstants.SIGKILL) } }
    }
}
