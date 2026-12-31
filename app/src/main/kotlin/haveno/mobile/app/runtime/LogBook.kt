package haveno.mobile.app.runtime

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The last few thousand lines from the app, Tor and the daemon, for the user to read and share. Kept in memory only. */
class LogBook(private val limit: Int = 4000) {
    private val lines = ArrayDeque<String>()
    private val _count = MutableStateFlow(0)

    /** Changes with every line; read [snapshot] when it does. */
    val count: StateFlow<Int> = _count

    @Synchronized
    fun add(source: String, line: String) {
        val clean = line.replace(ansi, "").trimEnd()
        if (clean.isEmpty()) return
        lines += "${LocalTime.now().format(time)} $source  $clean"
        while (lines.size > limit) lines.removeFirst()
        _count.value++
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun tail(source: String, n: Int): List<String> = lines.filter { it.contains(" $source  ") }.takeLast(n).map { it.substringAfter("  ") }

    private companion object {
        val ansi = Regex("\u001B\\[[0-9;]*m")
        /** With the seconds also on the full minute. */
        val time: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
