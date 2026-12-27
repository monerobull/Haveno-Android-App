package haveno.mobile.core.trade

import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.TradeSource
import haveno.mobile.store.StoredChat
import haveno.mobile.store.StoredLedger
import haveno.mobile.store.StoredTrade
import haveno.proto.grpc.ContractInfo
import haveno.proto.grpc.GetTradesRequest.Category
import haveno.proto.grpc.NotificationMessage
import haveno.proto.grpc.NotificationMessage.NotificationType
import haveno.proto.grpc.OfferInfo
import haveno.proto.grpc.TradeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import protobuf.ChatMessage
import protobuf.Dispute

/** The daemon list a trade is in. */
enum class Bucket { Open, Closed, Failed }

data class TradeRecord(
    val info: TradeInfo,
    val bucket: Bucket,
    /** When the daemon last confirmed this record. */
    val seenAt: Long,
    /** Since when the daemon no longer lists this trade in any list, or null if it does. */
    val missingSince: Long? = null,
) {
    val id: String get() = info.tradeId
    val view: TradeView by lazy { TradeView.of(info, bucket) }

    /** A trade that ended before any money was committed; the daemon deletes those. */
    val neverStarted: Boolean get() = missingSince != null && !info.isDepositsPublished && info.phase in setOf("", "INIT")
}

enum class Source { Open, Closed, Failed, Disputes }

data class SourceStatus(val updatedAt: Long? = null, val error: DaemonError? = null)

enum class ChatKind { Trader, Arbitrator }

data class LedgerState(
    val trades: Map<String, TradeRecord> = emptyMap(),
    val disputes: Map<String, Dispute> = emptyMap(),
    /** Trader chat by trade id. Arbitrator chat lives in [disputes]. */
    val chats: Map<String, List<ChatMessage>> = emptyMap(),
    val readUids: Set<String> = emptySet(),
    val sources: Map<Source, SourceStatus> = emptyMap(),
    /** My offers as last listed. */
    val offers: Map<String, OfferInfo> = emptyMap(),
    /** Offers the daemon took down by itself, until the user has seen that. */
    val lostOffers: Map<String, OfferInfo> = emptyMap(),
) {
    /** False until every list has been read at least once, so an empty screen is never mistaken for "no trades". */
    val complete: Boolean get() = Source.entries.all { sources[it]?.updatedAt != null }
    val firstError: DaemonError? get() = Source.entries.firstNotNullOfOrNull { sources[it]?.error }
    val updatedAt: Long? get() = Source.entries.map { sources[it]?.updatedAt }.let { all -> if (null in all) null else all.minOf { it!! } }

    fun messages(tradeId: String, kind: ChatKind): List<ChatMessage> = when (kind) {
        ChatKind.Trader -> chats[tradeId].orEmpty()
        ChatKind.Arbitrator -> disputes[tradeId]?.chatMessageList.orEmpty()
    }

    fun isMine(message: ChatMessage, tradeId: String, kind: ChatKind): Boolean = !message.isSystemMessage && when (kind) {
        // in the trader chat the daemon calls the taker "trader"
        ChatKind.Trader -> trades[tradeId]?.let { message.senderIsTrader == !it.info.offer.isMyOffer } ?: false
        ChatKind.Arbitrator -> message.senderIsTrader
    }

    fun unread(tradeId: String, kind: ChatKind): Int =
        messages(tradeId, kind).count { !it.isSystemMessage && it.uid !in readUids && !isMine(it, tradeId, kind) }

    fun unread(tradeId: String): Int = ChatKind.entries.sumOf { unread(tradeId, it) }

    /** Disputes whose trade is in none of the lists. Shown on their own rather than hidden. */
    val orphanDisputes: List<Dispute> get() = disputes.values.filter { it.tradeId !in trades }
}

/** Where the ledger survives restarts. */
interface LedgerStore {
    suspend fun load(): StoredLedger?
    suspend fun save(ledger: StoredLedger)
}

/**
 * The app's one source of truth for trades and disputes.
 *
 * The daemon spreads trades over three lists plus a dispute list, moves entries between them, answers none of them while
 * its wallet is starting, and only sends notifications for some changes. Reading those lists directly from a screen is
 * how trades "get lost". The ledger instead guarantees:
 *
 *  - A list that fails to load never hides what is already known; it is marked as out of date.
 *  - A trade is never dropped because the daemon stopped listing it. After double-checking, it is kept and flagged.
 *  - Every change is noticed by comparing states, so a notification missed while offline is still delivered later.
 *  - An offer of mine that ends without being taken or withdrawn is reported, because the daemon does that without a word.
 */
class TradeLedger(
    private val endpointId: String,
    private val source: TradeSource,
    private val store: LedgerStore,
    private val onEvents: suspend (List<TradeEvent>) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val refreshing = Mutex()
    private val _state = MutableStateFlow(LedgerState())
    val state: StateFlow<LedgerState> = _state

    private var dismissed: Set<String> = emptySet()
    /** Without earlier knowledge everything looks new; stay quiet until there is something to compare with. */
    private var hasBaseline = false
    /** Offers the user is withdrawing. */
    private val withdrawing = mutableSetOf<String>()
    /** Offers that are no longer listed, with the time this was first noticed. */
    private val unlisted = mutableMapOf<String, Long>()

    suspend fun load() = mutex.withLock {
        val stored = store.load()?.takeIf { it.endpointId == endpointId } ?: return@withLock
        dismissed = stored.dismissedTradeIdsList.toSet()
        hasBaseline = true
        _state.value = LedgerState(
            trades = stored.tradesList.associate {
                it.info.tradeId to TradeRecord(
                    it.info, Bucket.entries.getOrElse(it.bucket) { Bucket.Open }, it.seenAt, it.missingSince.takeIf { at -> at > 0 },
                )
            },
            disputes = stored.disputesList.associateBy { it.tradeId },
            chats = stored.chatsList.associate { it.tradeId to it.messagesList },
            readUids = stored.readUidsList.toSet(),
            offers = stored.offersList.associateBy { it.id },
            lostOffers = stored.lostOffersList.associateBy { it.id },
        )
    }

    /**
     * Reads the daemon's lists. A light refresh skips history and failed trades unless an open trade disappeared,
     * which means it moved to one of them.
     */
    suspend fun refresh(full: Boolean = true) = refreshing.withLock {
        // Reading can take minutes over Tor, so it happens outside [mutex]: pushed updates must not wait for it.
        val started = clock()
        val known = _state.value
        val lists = mutableMapOf<Bucket, List<TradeInfo>>()
        val results = mutableMapOf<Source, SourceStatus>()

        suspend fun <T> read(key: Source, block: suspend () -> T): T? = try {
            block().also { results[key] = SourceStatus(updatedAt = clock()) }
        } catch (t: Throwable) {
            results[key] = SourceStatus(updatedAt = known.sources[key]?.updatedAt, error = DaemonError.from(t))
            null
        }

        read(Source.Open) { source.trades(Category.OPEN) }?.let { lists[Bucket.Open] = it }
        val openIds = lists[Bucket.Open]?.mapTo(HashSet()) { it.tradeId }
        val moved = openIds != null && known.trades.values.any { it.bucket == Bucket.Open && it.missingSince == null && it.id !in openIds }
        if (full || moved || !known.complete) {
            read(Source.Closed) { source.trades(Category.CLOSED) }?.let { lists[Bucket.Closed] = it }
            read(Source.Failed) { source.trades(Category.FAILED) }?.let { lists[Bucket.Failed] = it }
        }
        val disputes = read(Source.Disputes) { source.disputes() }

        val listed = lists.values.flatten().mapTo(HashSet()) { it.tradeId }
        val absent = if (Bucket.entries.all { it in lists }) known.trades.values.filter { it.id !in listed && it.missingSince == null } else emptyList()
        // a daemon that is still starting may not have loaded everything yet
        val rechecked = if (absent.isNotEmpty() && fullyStarted()) absent.map { recheck(it) } else emptyList()

        val chats = mutableMapOf<String, List<ChatMessage>>()
        // the daemon only serves the chat of open trades; for the others the last copy is kept
        for (info in lists[Bucket.Open].orEmpty().filter { it.isDepositsPublished }) {
            try {
                chats[info.tradeId] = source.tradeChat(info.tradeId)
            } catch (t: Throwable) {
                if (DaemonError.from(t).kind != DaemonError.Kind.Rejected) break // connection trouble, not this trade
            }
        }

        mutex.withLock {
            val before = _state.value
            val trades = before.trades.toMutableMap()
            fun merge(record: TradeRecord) {
                val current = trades[record.id]
                // something pushed while we were reading is newer than what we read
                val newer = current != null && current.seenAt > started && before.trades[record.id] === current && known.trades[record.id] !== current
                if (!newer) trades[record.id] = record
            }
            // Open is read first and applied last: a trade reopened between the calls shows up in two lists and Open wins.
            for (bucket in listOf(Bucket.Failed, Bucket.Closed, Bucket.Open)) {
                lists[bucket]?.forEach { merge(TradeRecord(it, bucket, clock())) }
            }
            rechecked.forEach(::merge)
            trades.keys.removeAll { id -> id in dismissed && trades[id]?.missingSince != null }

            commit(before.copy(
                trades = trades,
                disputes = before.disputes + disputes.orEmpty().associate { it.tradeId to withKnownChat(it, before.disputes[it.tradeId]) },
                chats = before.chats + chats.mapValues { (id, messages) -> mergeChat(before.chats[id].orEmpty(), messages) },
                sources = before.sources + results,
            ))
        }
    }

    private fun withKnownChat(new: Dispute, old: Dispute?): Dispute {
        if (old == null || old == new) return old ?: new
        val merged = mergeChat(old.chatMessageList, new.chatMessageList)
        return if (merged.size == new.chatMessageCount) new else new.toBuilder().clearChatMessage().addAllChatMessage(merged).build()
    }

    private suspend fun fullyStarted(): Boolean = try {
        source.isAppInitialized()
    } catch (t: Throwable) {
        DaemonError.from(t)
        false
    }

    /** The trade is in no list. Ask for it by id before believing that, since it may have moved between our reads. */
    private suspend fun recheck(record: TradeRecord): TradeRecord = try {
        val info = source.trade(record.id)
        record.copy(info = info, seenAt = clock())
    } catch (t: Throwable) {
        if (DaemonError.from(t).kind == DaemonError.Kind.Rejected) record.copy(missingSince = clock()) else record
    }

    /** Applies a pushed update at once. Returns true if the lists should be read again soon. */
    suspend fun apply(message: NotificationMessage): Boolean = mutex.withLock {
        val before = _state.value
        when (message.type) {
            NotificationType.TRADE_UPDATE -> {
                put(message.trade, before)
                true
            }
            NotificationType.CHAT_MESSAGE -> {
                val chat = message.chatMessage
                if (chat.type == protobuf.SupportType.TRADE) {
                    commit(before.copy(chats = before.chats + (chat.tradeId to mergeChat(before.chats[chat.tradeId].orEmpty(), listOf(chat)))))
                } else {
                    before.disputes[chat.tradeId]?.let { dispute ->
                        val merged = dispute.toBuilder().clearChatMessage().addAllChatMessage(mergeChat(dispute.chatMessageList, listOf(chat))).build()
                        commit(before.copy(disputes = before.disputes + (chat.tradeId to merged)))
                    }
                }
                chat.tradeId !in before.trades || chat.type != protobuf.SupportType.TRADE
            }
            NotificationType.APP_INITIALIZED -> true
            else -> false
        }
    }

    /** Records a trade the daemon just returned, for example from taking an offer. */
    suspend fun put(info: TradeInfo) = mutex.withLock { put(info, _state.value) }

    private suspend fun put(info: TradeInfo, before: LedgerState) {
        val known = before.trades[info.tradeId]?.takeIf { it.missingSince == null }?.bucket ?: Bucket.Open
        val bucket = if (known == Bucket.Open && info.isCompleted) Bucket.Closed else known
        commit(before.copy(trades = before.trades + (info.tradeId to TradeRecord(info, bucket, clock()))))
    }

    suspend fun markRead(tradeId: String, kind: ChatKind) = mutex.withLock {
        val before = _state.value
        val uids = before.messages(tradeId, kind).map { it.uid }
        if (before.readUids.containsAll(uids)) return@withLock
        save(before.copy(readUids = before.readUids + uids))
    }

    /** Hides a trade the daemon no longer knows. It comes back by itself if the daemon lists it again. */
    suspend fun dismissMissing(tradeId: String) = mutex.withLock {
        val before = _state.value
        if (before.trades[tradeId]?.missingSince == null) return@withLock
        dismissed = dismissed + tradeId
        save(before.copy(trades = before.trades - tradeId))
    }

    /**
     * Compares my offers, as just listed by a daemon that has fully started, with those from before. The daemon removes an offer
     * when it is taken, but also when the coins set aside for it were spent, and it tells nobody about the latter.
     */
    suspend fun sawOffers(mine: List<OfferInfo>) = mutex.withLock {
        val before = _state.value
        val listed = mine.associateBy { it.id }
        unlisted.keys -= listed.keys
        val lost = mutableMapOf<String, OfferInfo>()
        val waiting = mutableMapOf<String, OfferInfo>()
        for ((id, offer) in before.offers - listed.keys) {
            if (before.trades[id]?.neverStarted == false || withdrawing.remove(id)) { unlisted -= id; continue }
            // the trade it turned into may not have been read yet
            val since = unlisted.getOrPut(id, clock)
            if ((before.sources[Source.Open]?.updatedAt ?: 0) > since) { lost[id] = offer; unlisted -= id } else waiting[id] = offer
        }
        val after = before.copy(offers = listed + waiting, lostOffers = before.lostOffers - listed.keys + lost)
        if (after.offers == before.offers && after.lostOffers == before.lostOffers) return@withLock
        if (lost.isNotEmpty()) onEvents(lost.keys.map { TradeEvent.OfferLost(it) })
        save(after)
    }

    /** Runs [withdraw], which takes down one of my offers, without reporting that as a loss. */
    suspend fun <T> withdrawing(offerId: String, withdraw: suspend () -> T): T {
        mutex.withLock { withdrawing += offerId }
        try {
            return withdraw()
        } catch (t: Throwable) {
            if (DaemonError.from(t).kind == DaemonError.Kind.Rejected) mutex.withLock { withdrawing -= offerId }
            throw t
        }
    }

    suspend fun dismissLostOffers() = mutex.withLock {
        if (_state.value.lostOffers.isNotEmpty()) save(_state.value.copy(lostOffers = emptyMap()))
    }

    private suspend fun commit(after: LedgerState) {
        val before = _state.value
        val events = if (!hasBaseline) emptyList() else buildList {
            for (record in after.trades.values) {
                val old = before.trades[record.id]
                if (old === record) continue
                if (record.missingSince != null) {
                    if (old?.missingSince == null && !record.neverStarted) add(TradeEvent.Vanished(record.id))
                } else {
                    addAll(eventsBetween(old, record))
                }
            }
            for ((id, messages) in after.chats) {
                addAll(newMessages(id, messages, before.chats[id].orEmpty(), ChatKind.Trader, after))
            }
            for ((id, dispute) in after.disputes) {
                if (before.disputes[id] === dispute) continue
                addAll(newMessages(id, dispute.chatMessageList, before.disputes[id]?.chatMessageList.orEmpty(), ChatKind.Arbitrator, after))
            }
        }
        // Tell first, then save: if the process dies in between, the user is told twice instead of never.
        if (events.isNotEmpty()) onEvents(events)
        var result = after
        if (!hasBaseline && after.sources[Source.Open]?.updatedAt != null) {
            hasBaseline = true
            // first contact with this account: old conversations are not news
            val old = after.trades.values.filter { it.bucket != Bucket.Open }.map { it.id }
            result = after.copy(readUids = after.readUids + old.flatMap { id -> ChatKind.entries.flatMap { after.messages(id, it) } }.map { it.uid })
        }
        if (result.trades != before.trades || result.disputes != before.disputes || result.chats != before.chats) save(result)
        else _state.value = result
    }

    private fun newMessages(id: String, now: List<ChatMessage>, old: List<ChatMessage>, kind: ChatKind, state: LedgerState): List<TradeEvent> {
        val known = old.mapTo(HashSet()) { it.uid }
        return now.filter { it.uid !in known && !it.isSystemMessage && it.uid !in state.readUids && !state.isMine(it, id, kind) }
            .map { TradeEvent.Message(id, it, kind == ChatKind.Arbitrator) }
    }

    private suspend fun save(after: LedgerState) {
        _state.value = after
        store.save(StoredLedger.newBuilder().apply {
            format = 1
            endpointId = this@TradeLedger.endpointId
            after.trades.values.forEach {
                addTrades(StoredTrade.newBuilder().setInfo(withoutSecrets(it.info)).setBucket(it.bucket.ordinal)
                    .setSeenAt(it.seenAt).setMissingSince(it.missingSince ?: 0))
            }
            after.disputes.values.forEach { addDisputes(withoutSecrets(it)) }
            after.chats.forEach { (id, messages) -> addChats(StoredChat.newBuilder().setTradeId(id).addAllMessages(messages)) }
            addAllReadUids(after.readUids)
            addAllDismissedTradeIds(dismissed)
            // the passphrase of a private offer is only needed while the daemon has it
            after.offers.values.forEach { addOffers(it.toBuilder().clearChallenge()) }
            after.lostOffers.values.forEach { addLostOffers(it.toBuilder().clearChallenge()) }
        }.build())
    }

    companion object {
        /** Union by uid in sending order. The newer copy wins because delivery flags change over time. */
        internal fun mergeChat(old: List<ChatMessage>, new: List<ChatMessage>): List<ChatMessage> {
            if (old == new) return old
            val byUid = LinkedHashMap<String, ChatMessage>()
            old.forEach { byUid[it.uid] = it }
            new.forEach { byUid[it.uid] = it }
            return byUid.values.sortedBy { it.date }
        }

        /** Both traders' bank details stay out of the saved copy; the daemon provides them again when connected. */
        internal fun withoutSecrets(info: TradeInfo): TradeInfo =
            info.toBuilder().clearContractAsJson().setContract(ContractInfo.getDefaultInstance()).build()

        internal fun withoutSecrets(dispute: Dispute): Dispute = dispute.toBuilder()
            .clearContractAsJson().clearMakerPaymentAccountPayload().clearTakerPaymentAccountPayload()
            .clearPayoutTxSerialized().clearContractHash().clearMakerContractSignature().clearTakerContractSignature()
            .apply {
                chatMessageBuilderList.forEach { message -> message.attachmentsBuilderList.forEach { it.clearBytes() } }
            }.build()
    }
}
