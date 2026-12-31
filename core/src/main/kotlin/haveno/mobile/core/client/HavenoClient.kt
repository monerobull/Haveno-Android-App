package haveno.mobile.core.client

import com.google.protobuf.ByteString
import haveno.mobile.core.text.tr
import haveno.mobile.core.trade.Side
import haveno.proto.grpc.*
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientInterceptors
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.AbstractStub
import io.grpc.stub.MetadataUtils
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import protobuf.Attachment
import protobuf.ChatMessage
import protobuf.Dispute
import protobuf.PaymentAccount
import protobuf.PaymentAccountForm
import protobuf.PaymentAccountFormField
import protobuf.PaymentMethod
import protobuf.TradeStatistics3

/** The part of the daemon that knows about trades. Split out so [haveno.mobile.core.trade.TradeLedger] is testable. */
interface TradeSource {
    /** True once the daemon has loaded all its data and runs its trade protocols. The lists answer before that. */
    suspend fun isAppInitialized(): Boolean
    suspend fun trades(category: GetTradesRequest.Category): List<TradeInfo>
    suspend fun trade(id: String): TradeInfo
    suspend fun disputes(): List<Dispute>
    suspend fun tradeChat(tradeId: String): List<ChatMessage>
    fun notifications(): Flow<NotificationMessage>
}

/**
 * Typed access to one Haveno daemon. Every failure surfaces as [DaemonError]; nothing is swallowed here.
 *
 * Reads have a deadline and are retried once if the daemon says we call too often. Calls that change something are
 * never retried automatically, because a lost reply does not mean the daemon did not act.
 */
class HavenoClient(val endpoint: Endpoint, channel: Channel, private val onClose: () -> Unit = {}) : TradeSource, Closeable {

    private val authed: Channel = ClientInterceptors.intercept(
        channel,
        MetadataUtils.newAttachHeadersInterceptor(Metadata().apply {
            put(Metadata.Key.of("password", Metadata.ASCII_STRING_MARSHALLER), endpoint.password)
        }),
    )
    private val readTimeout = if (endpoint is Endpoint.Remote) 60.seconds else 30.seconds

    private val version = GetVersionGrpcKt.GetVersionCoroutineStub(authed)
    private val account = AccountGrpcKt.AccountCoroutineStub(authed)
    private val disputes = DisputesGrpcKt.DisputesCoroutineStub(authed)
    private val notifications = NotificationsGrpcKt.NotificationsCoroutineStub(authed)
    private val connections = XmrConnectionsGrpcKt.XmrConnectionsCoroutineStub(authed)
    private val offers = OffersGrpcKt.OffersCoroutineStub(authed)
    private val paymentAccounts = PaymentAccountsGrpcKt.PaymentAccountsCoroutineStub(authed)
    private val price = PriceGrpcKt.PriceCoroutineStub(authed)
    private val statistics = GetTradeStatisticsGrpcKt.GetTradeStatisticsCoroutineStub(authed)
    private val shutdown = ShutdownServerGrpcKt.ShutdownServerCoroutineStub(authed)
    private val trades = TradesGrpcKt.TradesCoroutineStub(authed)
    private val wallets = WalletsGrpcKt.WalletsCoroutineStub(authed)

    private suspend fun <S : AbstractStub<S>, R> S.read(timeout: Duration = readTimeout, block: suspend S.() -> R): R {
        repeat(2) { attempt ->
            try {
                return withDeadlineAfter(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS).block()
            } catch (t: Throwable) {
                val error = DaemonError.from(t)
                if (error.kind != DaemonError.Kind.RateLimited || attempt > 0) throw error
                delay(1100) // the daemon counts calls per second
            }
        }
        error("unreachable")
    }

    private suspend fun <S : AbstractStub<S>, R> S.change(timeout: Duration = 3.minutes, block: suspend S.() -> R): R =
        try {
            withDeadlineAfter(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS).block()
        } catch (t: Throwable) {
            throw DaemonError.from(t)
        }

    // Lifecycle

    suspend fun version(): String = version.read(10.seconds) { getVersion(GetVersionRequest.getDefaultInstance()).version }

    /**
     * Whether this is the desktop client, or null if no answer came. It has no call that tells, but refuses the ones that are its user's own
     * business. This one does no harm where it is allowed.
     */
    suspend fun isDesktop(): Boolean? = try {
        checkMoneroNode()
        false
    } catch (e: DaemonError) {
        if (e.kind == DaemonError.Kind.OnlyOnComputer) true else if (e.outcomeUnknown) null else false
    }

    /** Asks the daemon to save everything and exit. Returns once it has done so. */
    suspend fun stop(timeout: Duration = 2.minutes) {
        shutdown.change(timeout) { stop(StopRequest.getDefaultInstance()) }
    }

    // Account

    suspend fun accountExists() = account.read { accountExists(AccountExistsRequest.getDefaultInstance()).accountExists }
    suspend fun isAccountOpen() = account.read { isAccountOpen(IsAccountOpenRequest.getDefaultInstance()).isAccountOpen }
    override suspend fun isAppInitialized() = account.read { isAppInitialized(IsAppInitializedRequest.getDefaultInstance()).isAppInitialized }

    suspend fun createAccount(password: String) {
        account.change { createAccount(CreateAccountRequest.newBuilder().setPassword(password).build()) }
    }

    /** [restoreDate] is `YYYY-MM-DD`. Give at most one of height and date; with neither, the whole chain is scanned. */
    suspend fun createAccountFromSeed(password: String, seed: String, restoreHeight: Long?, restoreDate: String?) {
        account.change(10.minutes) {
            createAccountFromSeed(CreateAccountFromSeedRequest.newBuilder().setPassword(password).setSeed(seed).apply {
                restoreHeight?.let { setRestoreHeight(it) }
                restoreDate?.let { setRestoreDate(it) }
            }.build())
        }
    }

    suspend fun openAccount(password: String) {
        account.change { openAccount(OpenAccountRequest.newBuilder().setPassword(password).build()) }
    }

    suspend fun changePassword(old: String, new: String) {
        account.change(10.minutes) { changePassword(ChangePasswordRequest.newBuilder().setOldPassword(old).setNewPassword(new).build()) }
    }

    suspend fun deleteAccount() {
        account.change { deleteAccount(DeleteAccountRequest.getDefaultInstance()) }
    }

    /** The whole account as a zip, in chunks. The daemon locks the account while this runs. */
    fun backupAccount(): Flow<ByteString> = account
        .backupAccount(BackupAccountRequest.getDefaultInstance())
        .map { it.zipBytes }
        .catch { throw DaemonError.from(it) }

    /** Uploads a backup zip of [total] bytes. The daemon restarts itself after the last chunk. */
    suspend fun restoreAccount(zip: InputStream, total: Long, onProgress: (Long) -> Unit) {
        val buffer = ByteArray(BACKUP_CHUNK_BYTES)
        var offset = 0L
        while (offset < total) {
            val read = zip.readNBytes(buffer, 0, buffer.size)
            if (read <= 0) throw DaemonError(DaemonError.Kind.Rejected, tr("The backup file is shorter than expected"))
            val request = RestoreAccountRequest.newBuilder()
                .setZipBytes(ByteString.copyFrom(buffer, 0, read))
                .setOffset(offset)
                .setTotalLength(total)
                .setHasMore(offset + read < total)
                .build()
            account.change(10.minutes) { restoreAccount(request) }
            offset += read
            onProgress(offset)
        }
    }

    // Trades

    override suspend fun trades(category: GetTradesRequest.Category): List<TradeInfo> =
        trades.read { getTrades(GetTradesRequest.newBuilder().setCategory(category).build()).tradesList }

    override suspend fun trade(id: String): TradeInfo = trades.read { getTrade(GetTradeRequest.newBuilder().setTradeId(id).build()).trade }

    override suspend fun tradeChat(tradeId: String): List<ChatMessage> =
        trades.read { getChatMessages(GetChatMessagesRequest.newBuilder().setTradeId(tradeId).build()).messageList }

    override fun notifications(): Flow<NotificationMessage> = notifications
        .registerNotificationListener(RegisterNotificationListenerRequest.getDefaultInstance())
        .catch { throw DaemonError.from(it) }

    /**
     * Takes [offer] exactly as shown: the daemon refuses if the maker edited it since, because the hash no longer matches.
     * Opening a trade needs several round trips between both traders and the arbitrator over Tor, hence the long deadline.
     */
    suspend fun takeOffer(offer: OfferInfo, paymentAccountId: String, amount: Long, passphrase: String): TradeInfo {
        val reply = trades.change(6.minutes) {
            takeOffer(TakeOfferRequest.newBuilder()
                .setOfferId(offer.id)
                .setOfferPayloadHash(offer.offerPayloadHash)
                .setPaymentAccountId(paymentAccountId)
                .setAmount(amount)
                .setChallenge(passphrase.trim())
                .build())
        }
        if (!reply.hasTrade()) {
            throw DaemonError(DaemonError.Kind.Rejected, reply.failureReason.description.ifBlank { tr("The offer is no longer available") })
        }
        return reply.trade
    }

    suspend fun confirmPaymentSent(tradeId: String) {
        trades.change { confirmPaymentSent(ConfirmPaymentSentRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    suspend fun confirmPaymentReceived(tradeId: String) {
        trades.change { confirmPaymentReceived(ConfirmPaymentReceivedRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    suspend fun requestCancel(tradeId: String) {
        trades.change { requestCancelTrade(RequestCancelTradeRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    /**
     * Agrees to the peer's request to cancel. A seller does so with a request of their own, which carries the payout for the buyer to
     * sign, and the buyer then finishes it. The daemon refuses [finishCancel] from a seller.
     */
    suspend fun agreeToCancel(tradeId: String, side: Side) = if (side == Side.Seller) requestCancel(tradeId) else finishCancel(tradeId)

    /** Buyer only: signs and publishes the payout the seller sent with their request or agreement. */
    suspend fun finishCancel(tradeId: String) {
        trades.change { confirmCancelTrade(ConfirmCancelTradeRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    suspend fun declineCancel(tradeId: String) {
        trades.change { declineCancelTrade(DeclineCancelTradeRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    /** Moves a paid-out trade to history. */
    suspend fun completeTrade(tradeId: String) {
        trades.change { completeTrade(CompleteTradeRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    suspend fun sendTradeMessage(tradeId: String, text: String) {
        trades.change { sendChatMessage(SendChatMessageRequest.newBuilder().setTradeId(tradeId).setMessage(text).build()) }
    }

    // Disputes

    override suspend fun disputes(): List<Dispute> = disputes.read { getDisputes(GetDisputesRequest.getDefaultInstance()).disputesList }

    suspend fun openDispute(tradeId: String) {
        disputes.change(5.minutes) { openDispute(OpenDisputeRequest.newBuilder().setTradeId(tradeId).build()) }
    }

    suspend fun sendDisputeMessage(disputeId: String, text: String, attachments: List<Attachment>) {
        disputes.change(5.minutes) {
            sendDisputeChatMessage(SendDisputeChatMessageRequest.newBuilder()
                .setDisputeId(disputeId).setMessage(text).addAllAttachments(attachments).build())
        }
    }

    suspend fun alert(): protobuf.Alert? =
        notifications.read { getAlert(GetAlertRequest.getDefaultInstance()) }.let { if (it.hasAlert()) it.alert else null }

    // Offers

    /** Empty [direction] or [currency] means all. */
    suspend fun offers(direction: String = "", currency: String = ""): List<OfferInfo> =
        offers.read { getOffers(GetOffersRequest.newBuilder().setDirection(direction).setCurrencyCode(currency).build()).offersList }

    suspend fun myOffers(direction: String = "", currency: String = ""): List<OfferInfo> =
        offers.read { getMyOffers(GetMyOffersRequest.newBuilder().setDirection(direction).setCurrencyCode(currency).build()).offersList }

    suspend fun offer(id: String): OfferInfo = offers.read { getOffer(GetOfferRequest.newBuilder().setId(id).build()).offer }
    suspend fun myOffer(id: String): OfferInfo = offers.read { getMyOffer(GetMyOfferRequest.newBuilder().setId(id).build()).offer }
    suspend fun postOffer(request: PostOfferRequest): OfferInfo = offers.change(6.minutes) { postOffer(request).offer }
    suspend fun editOffer(request: EditOfferRequest): OfferInfo = offers.change(6.minutes) { editOffer(request).offer }

    suspend fun setOfferActive(id: String, active: Boolean) {
        offers.change {
            if (active) activateOffer(ActivateOfferRequest.newBuilder().setOfferId(id).build())
            else deactivateOffer(DeactivateOfferRequest.newBuilder().setOfferId(id).build())
        }
    }

    suspend fun cancelOffer(id: String) {
        offers.change { cancelOffer(CancelOfferRequest.newBuilder().setId(id).build()) }
    }

    // Payment accounts

    suspend fun paymentAccounts(): List<PaymentAccount> =
        paymentAccounts.read { getPaymentAccounts(GetPaymentAccountsRequest.getDefaultInstance()).paymentAccountsList }

    suspend fun paymentMethods(): List<PaymentMethod> =
        paymentAccounts.read { getPaymentMethods(GetPaymentMethodsRequest.getDefaultInstance()).paymentMethodsList }

    suspend fun cryptoPaymentMethods(): List<PaymentMethod> = paymentAccounts.read {
        getCryptoCurrencyPaymentMethods(GetCryptoCurrencyPaymentMethodsRequest.getDefaultInstance()).paymentMethodsList
    }

    suspend fun paymentAccountForm(methodId: String): PaymentAccountForm = paymentAccounts.read {
        getPaymentAccountForm(GetPaymentAccountFormRequest.newBuilder().setPaymentMethodId(methodId).build()).paymentAccountForm
    }

    /** Returns null if [value] is fine for [field], otherwise the daemon's explanation. */
    suspend fun validateField(form: PaymentAccountForm, field: PaymentAccountFormField.FieldId, value: String): String? = try {
        paymentAccounts.read { validateFormField(ValidateFormFieldRequest.newBuilder().setForm(form).setFieldId(field).setValue(value).build()) }
        null
    } catch (e: DaemonError) {
        if (e.kind == DaemonError.Kind.Rejected) e.message else throw e
    }

    suspend fun createPaymentAccount(form: PaymentAccountForm): PaymentAccount = paymentAccounts.change {
        createPaymentAccount(CreatePaymentAccountRequest.newBuilder().setPaymentAccountForm(form).build()).paymentAccount
    }

    /** The only way to get an account for instant trades: the daemon has no form for those. See [PaymentForm.toInstantCrypto]. */
    suspend fun createCryptoAccount(request: CreateCryptoCurrencyPaymentAccountRequest): PaymentAccount =
        paymentAccounts.change { createCryptoCurrencyPaymentAccount(request).paymentAccount }

    suspend fun deletePaymentAccount(id: String) {
        paymentAccounts.change { deletePaymentAccount(DeletePaymentAccountRequest.newBuilder().setPaymentAccountId(id).build()) }
    }

    // Prices

    suspend fun marketPrices(): Map<String, Double> =
        price.read { getMarketPrices(MarketPricesRequest.getDefaultInstance()).marketPriceList }.associate { it.currencyCode to it.price }

    suspend fun tradeStatistics(): List<TradeStatistics3> =
        statistics.read(2.minutes) { getTradeStatistics(GetTradeStatisticsRequest.getDefaultInstance()).tradeStatisticsList }

    // Wallet

    suspend fun balances(): XmrBalanceInfo = wallets.read { getBalances(GetBalancesRequest.newBuilder().setCurrencyCode("XMR").build()).balances.xmr }
    suspend fun walletHeight(): GetWalletHeightReply = wallets.read(15.seconds) { getHeight(GetWalletHeightRequest.getDefaultInstance()) }
    suspend fun primaryAddress(): String = wallets.read { getXmrPrimaryAddress(GetXmrPrimaryAddressRequest.getDefaultInstance()).primaryAddress }
    suspend fun newSubaddress(): String = wallets.change { getXmrNewSubaddress(GetXmrNewSubaddressRequest.getDefaultInstance()).subaddress }
    suspend fun seed(): String = wallets.read { getXmrSeed(GetXmrSeedRequest.getDefaultInstance()).seed }
    suspend fun transactions(): List<XmrTx> = wallets.read { getXmrTxs(GetXmrTxsRequest.getDefaultInstance()).txsList }

    /** Builds and signs, but does not send. Pass the result to [relay]. */
    suspend fun createTx(address: String, amount: Long): XmrTx = wallets.change {
        createXmrTx(CreateXmrTxRequest.newBuilder()
            .addDestinations(XmrDestination.newBuilder().setAddress(address).setAmount(amount.toString())).build()).tx
    }

    /** Like [createTx] for everything that is spendable. */
    suspend fun createSweep(address: String): List<XmrTx> = wallets.change {
        createXmrSweepTxs(CreateXmrSweepTxsRequest.newBuilder().setAddress(address).build()).txsList
    }

    suspend fun relay(txs: List<XmrTx>): List<String> = wallets.change {
        relayXmrTxs(RelayXmrTxsRequest.newBuilder().addAllMetadatas(txs.map { it.metadata }).build()).hashesList
    }

    // Monero nodes

    suspend fun moneroNodes(): List<UrlConnection> = connections.read { getConnections(GetConnectionsRequest.getDefaultInstance()).connectionsList }
    suspend fun currentMoneroNode(): UrlConnection? =
        connections.read { getConnection(GetConnectionRequest.getDefaultInstance()) }.let { if (it.hasConnection()) it.connection else null }

    suspend fun checkMoneroNode(): UrlConnection? =
        connections.read { checkConnection(CheckConnectionRequest.getDefaultInstance()) }.let { if (it.hasConnection()) it.connection else null }

    suspend fun addMoneroNode(url: String, username: String, password: String) {
        connections.change {
            addConnection(AddConnectionRequest.newBuilder()
                .setConnection(UrlConnection.newBuilder().setUrl(url).setUsername(username).setPassword(password)).build())
        }
    }

    suspend fun removeMoneroNode(url: String) {
        connections.change { removeConnection(RemoveConnectionRequest.newBuilder().setUrl(url).build()) }
    }

    suspend fun useMoneroNode(url: String) {
        connections.change { setConnection(SetConnectionRequest.newBuilder().setUrl(url).build()) }
    }

    suspend fun autoSwitch(): Boolean = connections.read { getAutoSwitch(GetAutoSwitchRequest.getDefaultInstance()).autoSwitch }
    suspend fun setAutoSwitch(on: Boolean) {
        connections.change { setAutoSwitch(SetAutoSwitchRequest.newBuilder().setAutoSwitch(on).build()) }
    }

    override fun close() = onClose()

    companion object {
        const val MAX_MESSAGE_BYTES = 128 * 1024 * 1024
        private const val BACKUP_CHUNK_BYTES = 1024 * 1024

        fun connect(endpoint: Endpoint): HavenoClient = when (endpoint) {
            is Endpoint.Local -> {
                val channel: ManagedChannel = OkHttpChannelBuilder.forAddress("127.0.0.1", endpoint.port)
                    .usePlaintext()
                    .proxyDetector { null } // never send loopback traffic through a system proxy
                    .maxInboundMessageSize(MAX_MESSAGE_BYTES)
                    .build()
                HavenoClient(endpoint, channel) { channel.shutdownNow() }
            }
            is Endpoint.Remote -> {
                val http = OkHttpClient.Builder()
                    .proxy(endpoint.javaProxy())
                    .connectTimeout(60, TimeUnit.SECONDS) // building an onion circuit can take this long
                    .readTimeout(0, TimeUnit.SECONDS) // the notification stream is silent for hours; calls carry deadlines
                    .retryOnConnectionFailure(false) // a repeated request could act twice
                    // the desktop client drops idle connections after 30 seconds, and a request sent at that moment would be lost
                    .connectionPool(ConnectionPool(5, 20, TimeUnit.SECONDS))
                    .build()
                HavenoClient(endpoint, GrpcWebChannel(endpoint.url, http)) {
                    http.dispatcher.cancelAll()
                    http.dispatcher.executorService.shutdown()
                    http.connectionPool.evictAll()
                }
            }
        }
    }
}
