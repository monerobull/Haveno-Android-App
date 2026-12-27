package haveno.mobile.app.data

import android.util.AtomicFile
import haveno.mobile.core.trade.LedgerStore
import haveno.mobile.store.StoredLedger
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The saved copy of the trades, encrypted, replaced as a whole. */
class FileLedgerStore(directory: File, endpointId: String, private val vault: Vault) : LedgerStore {
    private val file = AtomicFile(File(directory.apply { mkdirs() }, "$endpointId.ledger"))

    override suspend fun load(): StoredLedger? = withContext(Dispatchers.IO) {
        runCatching { vault.decrypt(file.readFully())?.let(StoredLedger::parseFrom) }.getOrNull()
    }

    override suspend fun save(ledger: StoredLedger) = withContext(Dispatchers.IO) {
        val sealed = vault.encrypt(ledger.toByteArray())
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (t: Throwable) {
            file.failWrite(out)
            throw t
        }
    }
}
