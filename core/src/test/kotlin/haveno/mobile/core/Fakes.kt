package haveno.mobile.core

import haveno.mobile.core.client.DaemonError
import haveno.mobile.core.client.TradeSource
import haveno.mobile.core.trade.Bucket
import haveno.mobile.core.trade.LedgerStore
import haveno.mobile.store.StoredLedger
import haveno.proto.grpc.GetTradesRequest.Category
import haveno.proto.grpc.NotificationMessage
import haveno.proto.grpc.OfferInfo
import haveno.proto.grpc.TradeInfo
import kotlinx.coroutines.flow.MutableSharedFlow
import protobuf.ChatMessage
import protobuf.Dispute
import protobuf.SupportType

class FakeDaemon : TradeSource {
    val lists = Bucket.entries.associateWith { mutableListOf<TradeInfo>() }
    val disputes = mutableListOf<Dispute>()
    val chats = mutableMapOf<String, List<ChatMessage>>()
    val failing = mutableMapOf<String, DaemonError>()
    val pushed = MutableSharedFlow<NotificationMessage>()
    val calls = mutableListOf<String>()
    var started = true
    var beforeReply: suspend (String) -> Unit = {}

    private suspend fun call(name: String) {
        calls += name
        beforeReply(name)
        failing[name]?.let { throw it }
    }

    override suspend fun isAppInitialized() = started

    override suspend fun trades(category: Category): List<TradeInfo> {
        call(category.name)
        return lists.getValue(Bucket.entries[category.number]).toList()
    }

    override suspend fun trade(id: String): TradeInfo {
        call("trade")
        return lists.values.flatten().find { it.tradeId == id } ?: throw DaemonError(DaemonError.Kind.Rejected, "trade with id '$id' not found")
    }

    override suspend fun disputes(): List<Dispute> { call("disputes"); return disputes.toList() }
    override suspend fun tradeChat(tradeId: String): List<ChatMessage> { call("chat"); return chats[tradeId].orEmpty() }
    override fun notifications() = pushed

    fun set(bucket: Bucket, vararg trades: TradeInfo) = lists.getValue(bucket).run { clear(); addAll(trades) }
}

class MemoryStore : LedgerStore {
    var saved: StoredLedger? = null
    override suspend fun load() = saved
    // a round trip through bytes, like the real thing
    override suspend fun save(ledger: StoredLedger) { saved = StoredLedger.parseFrom(ledger.toByteArray()) }
}

fun offer(direction: String = "SELL", mine: Boolean = false): OfferInfo = OfferInfo.newBuilder()
    .setId("offer").setDirection(direction).setIsMyOffer(mine).setCounterCurrencyCode("EUR").setBaseCurrencyCode("XMR")
    .setPaymentMethodId("SEPA").setPaymentMethodShortName("SEPA").setBuyerSecurityDepositPct(0.15).setSellerSecurityDepositPct(0.15).build()

/** By default I am the buyer, taking someone's sell offer. */
fun trade(
    id: String = "aaaa-1", phase: String = "INIT", state: String = "PREPARATION", offer: OfferInfo = offer(),
    change: TradeInfo.Builder.() -> Unit = {},
): TradeInfo {
    val order = listOf("INIT", "DEPOSIT_REQUESTED", "DEPOSITS_PUBLISHED", "DEPOSITS_CONFIRMED", "DEPOSITS_UNLOCKED", "DEPOSITS_FINALIZED", "PAYMENT_SENT", "PAYMENT_RECEIVED")
    val at = order.indexOf(phase)
    return TradeInfo.newBuilder().setTradeId(id).setShortId(id.substringBefore('-')).setOffer(offer).setPhase(phase).setState(state)
        .setIsDepositsPublished(at >= 2).setIsDepositsConfirmed(at >= 3).setIsDepositsUnlocked(at >= 4).setIsDepositsFinalized(at >= 5)
        .setIsPaymentSent(at >= 6).setIsPaymentReceived(at >= 7).setHasValidDepositAmounts(at >= 4)
        .setPayoutState("PAYOUT_UNPUBLISHED").setDisputeState("NO_DISPUTE").setPeriodState("FIRST_HALF")
        .setBuyerCancelState("UNDEFINED").setSellerCancelState("UNDEFINED")
        .setTradeVolume("150").setAmount(1_000_000_000_000).apply(change).build()
}

fun chat(uid: String, tradeId: String = "aaaa-1", fromTaker: Boolean = false, type: SupportType = SupportType.TRADE, date: Long = 1): ChatMessage =
    ChatMessage.newBuilder().setUid(uid).setTradeId(tradeId).setSenderIsTrader(fromTaker).setType(type).setDate(date).setMessage("message $uid").build()

fun dispute(tradeId: String = "aaaa-1", vararg messages: ChatMessage): Dispute =
    Dispute.newBuilder().setId("$tradeId-7").setTradeId(tradeId).setState(Dispute.State.OPEN).addAllChatMessage(messages.toList()).build()
