package haveno.mobile.core.client

import haveno.mobile.core.trade
import haveno.proto.grpc.CheckConnectionReply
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

    @Test fun `tells the desktop client from a daemon`() = runBlocking {
        val refusal = "grpc-status: 9\r\ngrpc-message: Not available while the desktop application is running\r\n"
        server.enqueue(reply(trailers = refusal))
        assertEquals(true, client().isDesktop())
        assertEquals("/io.haveno.protobuffer.XmrConnections/CheckConnection", server.takeRequest().url.encodedPath)
        server.enqueue(reply(CheckConnectionReply.getDefaultInstance().toByteArray()))
        assertEquals(false, client().isDesktop())
        server.enqueue(MockResponse.Builder().code(502).build())
        assertNull(client().isDesktop())
        server.enqueue(reply(trailers = refusal))
        val error = kindOf { client().changePassword("old", "new") }
        assertEquals(DaemonError.Kind.OnlyOnComputer, error.kind)
        assertFalse(error.outcomeUnknown)
        server.enqueue(reply(trailers = "grpc-status: 9\r\ngrpc-message: something else\r\n"))
        assertEquals(DaemonError.Kind.Rejected, kindOf { client().trades(Category.OPEN) }.kind)
    }

    @Test fun `the code of the desktop client`() {
        val onion = "a".repeat(56) + ".onion"
        val code = Pairing.parse("$onion;0123456789abcdef")!!
        assertEquals(onion, code.address)
        assertEquals("0123456789abcdef", code.password)
        assertEquals("http://$onion:2134/", Endpoint.parseRemoteUrl(code.address).getOrThrow().toString())
        assertNull(code.key)
        // the remote node makes a UUID its password
        assertEquals("0f8fad5b-d9cb-469f-a165-70867728950e", Pairing.parse("$onion;0f8fad5b-d9cb-469f-a165-70867728950e")!!.password)
        for (other in listOf("", onion, "$onion;", ";secret", "node.example;secret", "monero:44AFFq5kSiGBoZ4NMDwYtN18", "havenohavenohaveno")) assertNull(other, Pairing.parse(other))
    }

    @Test fun `the code of the desktop client with a key for Tor`() {
        val onion = "a".repeat(56) + ".onion"; val key = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".repeat(2).take(52)
        val code = Pairing.parse("$onion;0123456789abcdef;$key")!!
        assertEquals(listOf(onion, "0123456789abcdef", key), listOf(code.address, code.password, code.key))
        // half a key must not end up in the password
        for (bad in listOf("", key.dropLast(1), key.lowercase(), "$key;x")) assertNull(bad, Pairing.parse("$onion;0123456789abcdef;$bad"))
        // checked with python: base64.b64encode(base64.b32decode(key + "===="))
        assertEquals("AEQyFMdCVLY1z4RlOlbXxnW+d98ARDIUx0JUtjXPhGU=", Pairing.keyForTor(key))
    }

    @Test fun `only a bare onion address gets the port for phones`() {
        val onion = "a".repeat(56) + ".onion"
        fun read(text: String) = Endpoint.parseRemoteUrl(text).getOrThrow().toString()
        assertEquals("http://$onion:2134/", read(onion))
        assertEquals("http://$onion:2134/", read("$onion/"))
        assertEquals("http://$onion/", read("$onion:80"))
        assertEquals("http://$onion:9999/", read("$onion:9999"))
        // what was saved means the same when it is read again
        for (saved in listOf("http://$onion/", "http://$onion:2134/", "https://node.example/", "http://127.0.0.1:3201/")) assertEquals(saved, read(saved))
        assertEquals("http://127.0.0.1/", read("127.0.0.1"))
    }

    @Test fun `address rules`() {
        val onion = "a".repeat(56) + ".onion"
        assertTrue(Endpoint.parseRemoteUrl("$onion:2134").isSuccess)
        assertTrue(Endpoint.parseRemoteUrl("https://node.example").isSuccess)
        assertTrue(Endpoint.parseRemoteUrl("http://node.example").isFailure)
        assertTrue(Endpoint.parseRemoteUrl("").isFailure)
    }
}
