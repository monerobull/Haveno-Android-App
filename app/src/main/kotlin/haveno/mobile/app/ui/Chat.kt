package haveno.mobile.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.protobuf.ByteString
import haveno.mobile.app.R
import haveno.mobile.app.session.Op
import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.text.Say
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.ChatKind
import haveno.mobile.core.trade.transcript
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import protobuf.Attachment
import protobuf.ChatMessage

@Composable
fun ChatScreen(tradeId: String, kind: ChatKind) {
    val session = LocalGraph.current.session
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by session.ledgerState.collectAsStateWithLifecycle()
    val messages = state.messages(tradeId, kind)
    val connected = connected()
    var draft by rememberSaveable { mutableStateOf("") }
    // picked files stay in memory only; after a restart the user picks them again
    var files by remember { mutableStateOf<List<Attachment>>(emptyList()) }
    var problem by remember { mutableStateOf<String?>(null) }
    val key = "chat/$tradeId/$kind"
    val op = operation(key)
    val sending = op is Op.Running
    // the text stays in the field until it is really sent
    OnDone(key) { draft = ""; files = emptyList() }

    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1); session.ledger()?.markRead(tradeId, kind) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { readFile(context, uri, MAX_FILES_BYTES - files.sumOf { it.bytes.size() }).fold({ files = files + it; problem = null }, { problem = it.message }) }
    }
    val dispute = state.disputes[tradeId]
    val transcriptName = "trade-chat-${tradeId.substringBefore('-')}.txt"
    val hasTranscript = kind == ChatKind.Arbitrator && state.messages(tradeId, ChatKind.Trader).any { !it.isSystemMessage }
    var choosing by remember { mutableStateOf(false) }
    fun pickFile() = pick.launch(arrayOf("image/*", "application/pdf", "text/plain"))
    fun attachTranscript() {
        val text = state.transcript(tradeId, MAX_FILES_BYTES - files.sumOf { it.bytes.size() })
        if (text == null) problem = tr("There is no room for the trade chat in this message. Send this one first.")
        else { files = files + Attachment.newBuilder().setFileName(transcriptName).setBytes(ByteString.copyFromUtf8(text)).build(); problem = null }
    }
    val open = if (kind == ChatKind.Trader) state.trades[tradeId]?.let { it.missingSince == null && it.bucket == haveno.mobile.core.trade.Bucket.Open } == true
    else dispute != null

    fun send() {
        val text = draft.trim(); val attached = files
        session.operations.start(key, tr("Sending")) {
            val client = session.client.value ?: throw DaemonError(DaemonError.Kind.NotReady, "")
            if (kind == ChatKind.Trader) client.sendTradeMessage(tradeId, text) else client.sendDisputeMessage(dispute!!.id, text, attached)
            session.ledger()?.refresh(full = false)
        }
    }

    Page(if (kind == ChatKind.Trader) tr("Trading peer") else tr("Arbitrator"), { nav.popBackStack() }, bottom = {
        if (op is Op.Failed) OpNotice(op) { session.operations.clear(key) }
        problem?.let { Small(it, color = palette.bad) }
        if (!open) Small(if (kind == ChatKind.Trader) tr("This trade is closed, so you cannot write here anymore.") else tr("There is no dispute yet."))
        else {
            files.forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Small("${file.fileName}, ${maxOf(1, file.bytes.size() / 1000)} kB", Modifier.weight(1f).clickable { openFile(context, file) }.padding(vertical = 8.dp), color = palette.accent)
                    IconAction(R.drawable.ic_close, tr("Remove {0}", file.fileName)) { files = files - file }
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                if (kind == ChatKind.Arbitrator && files.size < 3) Box {
                    IconAction(R.drawable.ic_attach, tr("Attach")) { if (hasTranscript) choosing = true else pickFile() }
                    DropdownMenu(choosing, { choosing = false }) {
                        DropdownMenuItem({ Text(tr("Chat with the other trader")) }, { choosing = false; attachTranscript() }, enabled = files.none { it.fileName == transcriptName })
                        DropdownMenuItem({ Text(tr("Picture or file")) }, { choosing = false; pickFile() })
                    }
                }
                OutlinedTextField(draft, { draft = it }, Modifier.weight(1f).noAutofill(), placeholder = { Text(tr("Message"), color = palette.soft) }, maxLines = 5, enabled = !sending,
                    shape = RoundedCornerShape(20.dp), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences))
                IconButton({ send() }, enabled = connected && !sending && (draft.isNotBlank() || files.isNotEmpty())) {
                    if (sending) CircularProgressIndicator(Modifier.padding(10.dp), strokeWidth = 2.dp)
                    else Glyph(R.drawable.ic_send, tr("Send"), tint = if (connected && (draft.isNotBlank() || files.isNotEmpty())) palette.accent else palette.soft)
                }
            }
        }
    }) { inner ->
        LazyColumn(Modifier.padding(inner).fillMaxSize(), list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (kind == ChatKind.Trader) item { Small(tr("End-to-end encrypted. If there is a dispute, each of you can show this chat to the arbitrator. Never share your seed words or passwords.")) }
            if (hasTranscript) item { Small(tr("The arbitrator cannot see your chat with the other trader. Use the paperclip to attach it.")) }
            if (messages.isEmpty()) item { Empty(tr("No messages yet"), if (kind == ChatKind.Trader) tr("Say hello, or ask if something is unclear.") else tr("The arbitrator will write here.")) }
            items(messages, { it.uid }) { Bubble(it, state.isMine(it, tradeId, kind)) { file -> openFile(context, file) } }
        }
    }
}

@Composable
private fun Bubble(message: ChatMessage, mine: Boolean, onOpen: (Attachment) -> Unit) {
    if (message.isSystemMessage) { Panel(color = palette.raised, padding = 12.dp) { Body(message.message, color = palette.soft); Small(dateTime(message.date)) }; return }
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp, 16.dp, if (mine) 4.dp else 16.dp, if (mine) 16.dp else 4.dp))
                .background(if (mine) palette.accentWash else palette.surface).padding(horizontal = 14.dp, vertical = 10.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            if (message.message.isNotBlank()) SelectionContainer { Text(message.message, style = MaterialTheme.typography.bodyLarge) }
            message.attachmentsList.forEach { file ->
                val here = !file.bytes.isEmpty
                Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = here) { onOpen(file) }.padding(vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Glyph(R.drawable.ic_document_text_outline, null, tint = palette.accent, size = 18.dp)
                    Text(file.fileName + if (here) "" else tr(" (connect to open)"), style = MaterialTheme.typography.bodyMedium, color = palette.accent)
                }
            }
            val lost = mine && (message.sendMessageError.isNotBlank() || message.ackError.isNotBlank())
            val delivery = when {
                !mine -> null
                lost -> tr("not delivered")
                message.acknowledged || message.arrived -> tr("delivered")
                message.storedInMailbox -> tr("waiting for them to come online")
                else -> tr("sending")
            }
            Small(listOfNotNull(dateTime(message.date), delivery).joinToString(" · "), color = if (lost) palette.bad else palette.soft)
        }
    }
}

/**
 * The network drops messages above 200 kB, which most screenshots exceed. Pictures are therefore made smaller, which
 * also removes hidden data such as the place where they were taken.
 */
private suspend fun readFile(context: Context, uri: Uri, room: Int): Result<Attachment> = withContext(Dispatchers.IO) {
    runCatching {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
        require(room > 20_000) { tr("There is no room for another file in this message. Send this one first.") }
        if (context.contentResolver.getType(uri)?.startsWith("image/") == true) {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 2000) decoder.setTargetSize(info.size.width * 2000 / longest, info.size.height * 2000 / longest)
            }
            var scaled = bitmap
            while (true) {
                for (quality in listOf(88, 75, 60, 45)) {
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    if (out.size() <= room) return@runCatching Attachment.newBuilder().setFileName(name.substringBeforeLast('.').takeLast(80) + ".jpg").setBytes(ByteString.copyFrom(out.toByteArray())).build()
                }
                require(scaled.width > 300) { tr("This picture cannot be made small enough.") }
                scaled = Bitmap.createScaledBitmap(scaled, scaled.width * 3 / 4, scaled.height * 3 / 4, true)
            }
            error("unreachable")
        }
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readNBytes(room + 1) }
        require(bytes.size <= room) { tr("This file is too big. The network allows {0} kB per message. A screenshot of it works.", MAX_FILES_BYTES / 1000) }
        Attachment.newBuilder().setFileName(name.takeLast(100)).setBytes(ByteString.copyFrom(bytes)).build()
    }
}

/** Files come from strangers: nothing is opened by the app itself, and the name cannot lead out of the folder. */
private fun openFile(context: Context, file: Attachment) {
    val folder = File(context.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
    val target = File(folder, file.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').takeLast(80).ifEmpty { "file" })
    target.writeBytes(file.bytes.toByteArray())
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
    val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(target.extension.lowercase()) ?: "application/octet-stream"
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(view, file.fileName)) }
}

private const val MAX_FILES_BYTES = 180_000
