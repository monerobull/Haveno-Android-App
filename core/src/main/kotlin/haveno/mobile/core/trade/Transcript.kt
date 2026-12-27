package haveno.mobile.core.trade

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The trader chat as text for the arbitrator, who cannot see it otherwise. Null if nothing was written.
 * If it is longer than [maxBytes], the oldest messages are left out and the text says so.
 */
fun LedgerState.transcript(tradeId: String, maxBytes: Int): String? {
    val record = trades[tradeId] ?: return null
    val messages = messages(tradeId, ChatKind.Trader).sortedBy { it.date }
    if (messages.none { !it.isSystemMessage }) return null
    val me = record.view.side
    val peer = Side.entries.first { it != me }
    val entries = messages.map { message ->
        val mine = isMine(message, tradeId, ChatKind.Trader)
        val who = when { message.isSystemMessage -> "Haveno"; mine -> me.name; else -> peer.name }
        val lost = mine && (message.sendMessageError.isNotBlank() || message.ackError.isNotBlank())
        // indented, so that nobody can write a message that looks like one from the other side
        "${time.format(Instant.ofEpochMilli(message.date))}  $who${if (lost) " (not delivered)" else ""}\n" + message.message.lines().joinToString("\n") { "    $it" } + "\n\n"
    }
    fun head(left: Int) = "Chat between the traders of $tradeId\nSaved by the ${me.name.lowercase()}'s app. Times are UTC.\n" +
        (if (left > 0) "The $left oldest messages did not fit and are missing.\n" else "") + "\n"
    val sizes = entries.map { it.toByteArray().size }
    var from = 0
    var size = sizes.sum()
    while (from < entries.size && head(from).toByteArray().size + size > maxBytes) size -= sizes[from++]
    return if (from == entries.size) null else head(from) + entries.drop(from).joinToString("")
}

private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)
