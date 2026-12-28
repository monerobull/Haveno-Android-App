package haveno.mobile.core.network

import haveno.mobile.core.network.Approvals.Verdict
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.bouncycastle.bcpg.ArmoredOutputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.openpgp.PGPKeyPair
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.PGPSignatureGenerator
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class UpdateTest {
    // what RetoSwap really published
    private fun real(name: String) = javaClass.getResourceAsStream("/release/$name")!!.readBytes()
    private val realKey = real("key.asc").decodeToString()

    @Test fun `accepts RetoSwap's real releases`() {
        val v15 = SignedHashes.verify(real("1.15.0-reto.hashes"), real("1.15.0-reto.hashes.sig"), realKey)
        assertEquals("2f50fecb3149e369d448e711778e154785ea3ec964d0340d04a92bf8c67bde05", v15.of("daemon-linux-aarch64.jar"))
        assertEquals("13d639638ead7850d806b90fb8d997b7682b6f80524b643f9f2c9fc12d752b06", v15.of("daemon-linux-x86_64.jar"))
        assertEquals("12dad18c22e24af86179bc42e5898018a32936c169ba3ba52505f611ae1f53f2", v15.of("daemon-macos-aarch64.jar")) // has a space after its name
        val v14 = SignedHashes.verify(real("1.14.0-reto.hashes"), real("1.14.0-reto.hashes.sig"), realKey)
        assertEquals(1798039251, v15.signed); assertTrue(v14.signed < v15.signed)
        assertEquals("DAA2 4D87 8B8D 36C9 0120 A897 CA02 DAC1 2DAE 2D0F", SignedHashes.fingerprint(realKey))
        assertNull(SignedHashes.fingerprint("hello")); assertEquals(SignedHashes.fingerprint(realKey), SignedHashes.fingerprint(realKey.replace("\n", "\r\n"))) // like the file on their website
    }

    private fun refused(block: () -> Unit) = runCatching(block).exceptionOrNull().let { assertTrue("$it", it is BadLink); it!!.message!! }

    @Test fun `refuses anything that was not signed`() {
        val list = real("1.15.0-reto.hashes"); val signature = real("1.15.0-reto.hashes.sig")
        val manipulated = "The signature of this release is wrong. It may have been manipulated."
        for (i in listOf(0, 40, list.size - 1)) assertEquals(manipulated, refused { SignedHashes.verify(list.clone().also { it[i] = (it[i] + 1).toByte() }, signature, realKey) })
        assertEquals(manipulated, refused { SignedHashes.verify(list + '\n'.code.toByte(), signature, realKey) })
        assertEquals(manipulated, refused { SignedHashes.verify(list, real("1.14.0-reto.hashes.sig"), realKey) })
        assertEquals(manipulated, refused { SignedHashes.verify(list, ByteArray(0), realKey) })
        // the signing time is part of what is signed
        for (i in signature.indices.drop(3)) assertTrue("$i", runCatching { SignedHashes.verify(list, signature.clone().also { it[i] = (it[i].toInt() xor 1).toByte() }, realKey) }.map { it.signed }.getOrNull().let { it == null || it == 1798039251L })
        assertTrue(refused { SignedHashes.verify(list, signature, Signer().key) }.contains("another key"))
        assertTrue(refused { SignedHashes.verify(list, signature, realKey).of("missing.jar") }.contains("does not have"))
    }

    @Test fun `a file listed twice counts as missing`() {
        val signer = Signer(); val list = "a.jar\nsha256:${"1".repeat(64)}\n\na.jar\nsha256:${"2".repeat(64)}\nb.jar\nsha256:${"3".repeat(64)}".toByteArray()
        val hashes = SignedHashes.verify(list, signer.sign(list, 5000), signer.key)
        assertEquals("3".repeat(64), hashes.of("b.jar")); refused { hashes.of("a.jar") }
    }

    @Test fun `versions and approvals`() {
        fun v(text: String) = HavenoVersion.parse(text)!!
        assertTrue(v("1.9.0") < v("1.10.0")); assertTrue(v("1.2.3") < v("1.2.3.1")); assertEquals(v("1.16"), v("1.16.0"))
        assertEquals(v("1.14.0"), HavenoVersion.ofRelease("v1.14.0-reto-release")); assertNull(HavenoVersion.ofRelease("nightly"))
        val a = Approvals.parse("# comment\n1.16\n 1.17 needs 2 # soon\n!1.16.2\n\n!1.15.4\n1.18 needs 1", "1.15.0", 1)!!
        for ((version, verdict) in mapOf("1.15.0" to Verdict.Works, "1.15.9" to Verdict.Works, "1.15.4" to Verdict.Blocked, "1.16.0" to Verdict.Works, "1.16.1" to Verdict.Works, "1.16.2" to Verdict.Blocked,
            "1.16.2.1" to Verdict.Blocked, "1.160.0" to Verdict.Unknown, "1.17.3" to Verdict.NeedsApp, "1.18.0" to Verdict.Works, "1.1.6" to Verdict.Unknown, "1.14.0" to Verdict.Unknown, "x" to Verdict.Unknown)) assertEquals(version, verdict, a.of(version))
        for (bad in listOf("<html>", "1.16 needs", "1", "1.16 1.17")) assertNull(bad, Approvals.parse(bad, "1.15.0", 1))
    }

    // a network with releases of its own

    private class Signer {
        private val pair: PGPKeyPair = BcPGPKeyPair(PublicKeyAlgorithmTags.EDDSA_LEGACY, Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(java.security.SecureRandom())) }.generateKeyPair(), Date(1_000_000))
        val key: String = ByteArrayOutputStream().also { out -> ArmoredOutputStream(out).use { PGPPublicKeyRing(listOf(pair.publicKey)).encode(it) } }.toString()
        fun sign(data: ByteArray, seconds: Long): ByteArray = PGPSignatureGenerator(BcPGPContentSignerBuilder(pair.publicKey.algorithm, HashAlgorithmTags.SHA512), pair.publicKey).run {
            init(PGPSignature.BINARY_DOCUMENT, pair.privateKey)
            setHashedSubpackets(PGPSignatureSubpacketGenerator().apply { setSignatureCreationTime(false, Date(seconds * 1000)) }.generate())
            update(data); generate().encoded
        }
    }

    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private val releases = mutableListOf<String>()
    private val base get() = server.url("").toString().trimEnd('/')
    private val signer = Signer()
    private val installed get() = Network("reto", "Reto", false, "chosen", Fees(0.001, 0.02, 0.021), Fees(0.001, 0.008, 0.009), "1.15.0",
        mapOf("arm64-v8a" to Download("$base/o/p/releases/download/v1.15.0/daemon-linux-aarch64.jar", 5, "00")), signed = 1000, key = signer.key, ownName = "Reto")

    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Where the project's page of the latest release leads to, or null if GitHub refuses. */
    private var latest: String? = "/o/p/releases/tag/v0.3.0"

    @Test fun `finds the latest version of the app`() = runBlocking {
        suspend fun ask(http: OkHttpClient = OkHttpClient(), link: String = "$base/o/p") = AppRelease.latest(http, link, base)
        assertEquals(HavenoVersion.parse("0.3.0"), ask()); assertEquals(HavenoVersion.parse("0.3.0"), ask(link = "$base/o/p/"))
        assertTrue("$asked", asked.all { it.startsWith("HEAD ") }) // the page itself is large
        latest = "/o/p/releases"; assertNull(ask())
        latest = null; assertTrue(runCatching { ask() }.exceptionOrNull() is java.io.IOException)
        asked.clear(); assertNull(ask(link = "https://example.org/o/p")); assertTrue(asked.isEmpty())
    }

    @Test fun `asks for the latest version only through the proxy`() = runBlocking {
        // takes a SOCKS request and notes which name was asked for
        java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { socks ->
            var name: String? = null
            val proxy = kotlin.concurrent.thread {
                runCatching { socks.accept().use { client ->
                    val from = java.io.DataInputStream(client.getInputStream()); val to = client.getOutputStream()
                    from.readByte(); repeat(from.readUnsignedByte()) { from.readByte() }; to.write(byteArrayOf(5, 0)); to.flush()
                    from.readByte(); from.readByte(); from.readByte()
                    if (from.readByte().toInt() == 3) name = ByteArray(from.readUnsignedByte()).also(from::readFully).decodeToString()
                    to.write(byteArrayOf(5, 1, 0, 1, 0, 0, 0, 0, 0, 0)); to.flush() // refused
                } }
            }
            val http = OkHttpClient().newBuilder().proxy(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", socks.localPort))).build()
            assertTrue(runCatching { AppRelease.latest(http, "https://github.com.invalid/o/p", "https://github.com.invalid") }.exceptionOrNull() is java.io.IOException)
            proxy.join(5000)
            // the proxy got the name, so the phone did not look it up itself
            assertEquals("github.com.invalid", name)
        }
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += "${request.method} ${request.url.encodedPath}"
                if (request.url.encodedPath == "/o/p/releases/latest") return latest?.let { MockResponse.Builder().code(302).addHeader("Location", base + it).build() } ?: MockResponse(code = 429)
                if (request.method == "HEAD" && request.url.encodedPath.startsWith("/o/p/releases")) return MockResponse()
                if (request.url.encodedPath == "/api/repos/o/p/releases") return MockResponse(body = releases.joinToString(",", "[", "]"))
                val bytes = files[request.url.encodedPath] ?: return MockResponse(code = 404)
                val range = request.headers["Range"]?.removePrefix("bytes=")?.split('-')?.map { it.toInt() } ?: return MockResponse.Builder().body(Buffer().write(bytes)).build()
                return MockResponse.Builder().code(206).addHeader("Content-Range", "bytes ${range[0]}-${range[1]}/${bytes.size}").body(Buffer().write(bytes, range[0], range[1] - range[0] + 1)).build()
            }
        }
        server.start()
    }
    @After fun stop() = server.close()

    /** The smallest class file with these constants. */
    private fun type(constants: Map<String, Any>) = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).run {
            writeInt(0xCAFEBABE.toInt()); writeInt(61)
            writeShort(2 + 3 * constants.size)
            writeByte(1); writeUTF("ConstantValue")
            // three places each: the name, then a text and what points to it, or a number, which takes two
            constants.entries.forEachIndexed { i, (name, value) -> writeByte(1); writeUTF(name); if (value is String) { writeByte(1); writeUTF(value); writeByte(8); writeShort(3 + 3 * i) } else { writeByte(6); writeDouble(value as Double) } }
            writeShort(0); writeShort(0); writeShort(0); writeShort(0); writeShort(constants.size)
            constants.values.forEachIndexed { i, value -> val at = 2 + 3 * i; writeShort(0); writeShort(at); writeShort(at); writeShort(1); writeShort(1); writeInt(2); writeShort(if (value is String) at + 2 else at + 1) }
        }
    }.toByteArray()

    private fun jar(version: String, name: String = "Reto", taker: Double = 0.02) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            fun put(path: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(path)); zip.write(bytes) }
            put("haveno/core/trade/HavenoUtils.class", type(listOf("TRADITIONAL", "CRYPTO").flatMap { listOf("MAKER_FEE_PCT_$it" to 0.001, "TAKER_FEE_PCT_$it" to taker, "MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_$it" to 0.001 + 0.008) }.toMap()))
            put("haveno/core/app/HavenoExecutable.class", type(mapOf("DEFAULT_APP_NAME" to name)))
            put("haveno/common/app/Version.class", type(mapOf("VERSION" to version)))
            put("xmr_mainnet.seednodes", ("a".repeat(56) + ".onion:2002").toByteArray())
        }
    }.toByteArray()

    private fun release(tag: String, jar: ByteArray?, signedAt: Long? = null, by: Signer = signer, extra: String = "") {
        val at = "/o/p/releases/download/$tag/"
        val assets = mutableListOf<String>()
        fun put(name: String, bytes: ByteArray, sha: String = "ab".repeat(32)) { files[at + name] = bytes; assets += """{"name":"$name","browser_download_url":"$base$at$name","size":${bytes.size},"digest":"sha256:$sha"}""" }
        if (jar != null) put("daemon-linux-aarch64.jar", jar)
        if (signedAt != null) { val list = "daemon-linux-aarch64.jar\nsha256:${"cd".repeat(32)}\n".toByteArray(); put("$tag.hashes", list); put("$tag.hashes.sig", by.sign(list, signedAt)) }
        releases += """{"tag_name":"$tag","assets":[${assets.joinToString(",")}]$extra}"""
    }

    private fun check(approved: String = "1.16", network: Network = installed) =
        runBlocking { DaemonRelease(OkHttpClient(), "arm64-v8a", Approvals.parse(approved, "1.15.0", 1)!!, base, "$base/api").update(network) }
    private fun problem(approved: String = "1.16", network: Network = installed) = refused { check(approved, network) }

    @Test fun `offers the newest approved release and keeps what makes up the network`() {
        release("v1.17.0", jar("1.17.0"), 4000); release("v1.16.1-reto", jar("1.16.1", taker = 0.01), 3000); release("v1.16.0", jar("1.16.0"), 2000); release("v1.15.0", jar("1.15.0"), 1000)
        val new = (check() as Update.Ready).network
        assertEquals("1.16.1", new.version); assertEquals(3000L, new.signed); assertEquals(0.01, new.traditional.taker, 0.0); assertEquals(0.009, new.crypto.makerForBoth, 0.0)
        assertEquals("cd".repeat(32), new.daemon.getValue("arm64-v8a").sha256) // the signed one, not the one GitHub gives
        assertEquals(installed, installed.updated(new).copy(version = "1.15.0", release = "1.15.0", traditional = installed.traditional, crypto = installed.crypto, daemon = installed.daemon, signed = 1000))
        assertEquals("chosen", new.dataName); assertTrue(installed.isOlderThan(new)); assertFalse(new.isOlderThan(installed))
        assertEquals(Update.None, check(network = new.copy(release = "1.17.0")))
    }

    @Test fun `waits for the approval`() {
        release("v1.16.0", jar("1.16.0"), 2000)
        assertEquals(Update.Unchecked("1.16.0"), check("")); assertEquals(Update.NeedsApp("1.16.0"), check("1.16 needs 2")); assertEquals(Update.None, check("1.16\n!1.16.0"))
    }

    @Test fun `a fix that still calls itself the same has to be signed later`() {
        release("v1.15.1", jar("1.15.0"), 2000)
        assertEquals("1.15.1", (check() as Update.Ready).version)
        releases.clear(); release("v1.15.1", jar("1.15.0"), 1000)
        assertTrue(problem().contains("older daemon"))
    }

    @Test fun `does not go back`() {
        release("v1.16.0", jar("1.14.0"), 2000); assertTrue(problem().contains("older daemon"))
        releases.clear(); release("v1.16.0", jar("1.16.0"), 900); assertTrue(problem().contains("older daemon"))
        releases.clear(); release("v1.14.0", jar("1.14.0"), 2000); assertEquals(Update.None, check())
    }

    @Test fun `without the right signature there is no update`() {
        release("v1.16.0", jar("1.16.0")); assertTrue(problem().contains("is not signed"))
        releases.clear(); release("v1.16.0", jar("1.16.0"), 2000, Signer()); assertTrue(problem().contains("another key"))
        // a network without a key gets GitHub's checksum
        assertEquals("ab".repeat(32), (check(network = installed.copy(key = null, signed = null)) as Update.Ready).network.daemon.getValue("arm64-v8a").sha256)
    }

    @Test fun `skips what is not for phones or not final, and refuses another network`() {
        release("v1.16.2", null, 5000); release("v1.16.1", jar("1.16.1"), 4000, extra = ""","prerelease":true""")
        assertEquals(Update.None, check())
        release("v1.16.0", jar("1.16.0", name = "Other"), 3000)
        assertTrue(problem().contains("for another network"))
        // what is inside has to be approved, not only the name of the release
        releases.clear(); release("v1.16.0", jar("1.17.0"), 3000); assertEquals(Update.Unchecked("1.16.0"), check())
    }
}
