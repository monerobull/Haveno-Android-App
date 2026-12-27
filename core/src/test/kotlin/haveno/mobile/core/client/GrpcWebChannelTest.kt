package haveno.mobile.core.client

import haveno.mobile.core.trade
import haveno.proto.grpc.GetTradesReply
import haveno.proto.grpc.GetTradesRequest.Category
import haveno.proto.grpc.NotificationMessage
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class GrpcWebChannelTest {
    private val server = MockWebServer()
    @Before fun start() = server.start()
    @After fun stop() = server.close()
    private fun client() = HavenoClient.connect(Endpoint.Remote(server.url("/"), "secret", null))

    private fun reply(vararg messages: ByteArray, trailers: String = "grpc-status: 0\r\n", cut: Boolean = false) = MockResponse.Builder()
        .addHeader("content-type", "application/grpc-web+proto")
        .body(Buffer().apply {
            messages.forEach { writeByte(0).writeInt(it.size).write(it) }
            if (!cut) writeByte(0x80).writeInt(trailers.length).writeUtf8(trailers)
        }).build()

    private fun kindOf(block: suspend () -> Unit) = runBlocking { runCatching { block() }.exceptionOrNull() as DaemonError }

    @Test fun `unary call`() = runBlocking {
        server.enqueue(reply(GetTradesReply.newBuilder().addTrades(trade("a-1")).build().toByteArray()))
        assertEquals("a-1", client().trades(Category.OPEN).single().tradeId)
        val request = server.takeRequest()
        assertEquals("/io.haveno.protobuffer.Trades/GetTrades", request.url.encodedPath)
        assertEquals("secret", request.headers["password"])
    }

    @Test fun `stream delivers in order and ends`() = runBlocking {
        val sent = (1..50).map { NotificationMessage.newBuilder().setId("$it").build() }
        server.enqueue(reply(*sent.map { it.toByteArray() }.toTypedArray()))
        assertEquals(sent, client().notifications().toList())
    }

    @Test fun `errors keep their meaning`() {
        server.enqueue(reply(trailers = "grpc-status: 2\r\ngrpc-message: wallet is not yet available\r\n"))
        assertEquals(DaemonError.Kind.NotReady, kindOf { client().trades(Category.OPEN) }.kind)
        server.enqueue(MockResponse.Builder().addHeader("grpc-status", "16").addHeader("grpc-message", "incorrect%20password").build())
        kindOf { client().trades(Category.OPEN) }.let { assertEquals(DaemonError.Kind.WrongPassword, it.kind); assertEquals("incorrect password", it.message) }
        server.enqueue(MockResponse.Builder().code(502).build())
        assertEquals(DaemonError.Kind.Unreachable, kindOf { client().trades(Category.OPEN) }.kind)
    }

    @Test fun `a reply cut short is never a success`() {
        server.enqueue(reply(GetTradesReply.getDefaultInstance().toByteArray(), cut = true))
        val error = kindOf { client().confirmPaymentSent("a-1") }
        assertTrue(error.outcomeUnknown)
    }

    @Test fun `address rules`() {
        val onion = "a".repeat(56) + ".onion"
        assertTrue(Endpoint.parseRemoteUrl("$onion:2134").isSuccess)
        assertTrue(Endpoint.parseRemoteUrl("https://node.example").isSuccess)
        assertTrue(Endpoint.parseRemoteUrl("http://node.example").isFailure)
        assertTrue(Endpoint.parseRemoteUrl("").isFailure)
    }
}
