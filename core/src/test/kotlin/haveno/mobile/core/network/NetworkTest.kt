package haveno.mobile.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Compiled like the daemon's classes, so the test reads a real class file. */
@Suppress("unused")
private object Sample {
    const val DEFAULT_APP_NAME = "Haveno-test"
    const val VERSION = "1.15.0"
    const val LONG = 5_000_000_000L
    const val MAKER_FEE_PCT_TRADITIONAL = 0.001; const val TAKER_FEE_PCT_TRADITIONAL = 0.02; const val MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_TRADITIONAL = 0.021
    const val MAKER_FEE_PCT_CRYPTO = 0.001; const val TAKER_FEE_PCT_CRYPTO = 0.008; const val MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_CRYPTO = 0.009
}

class NetworkTest {
    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private val requests = mutableListOf<String>()
    private var ranges = true

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                synchronized(requests) { requests += path }
                if (path == "/o/p/releases/latest") return MockResponse.Builder().code(302).addHeader("Location", "/o/p/releases/tag/v1").build()
                if (path == "/o/p/releases/tag/v1") return MockResponse(code = 200)
                val bytes = files[path] ?: return MockResponse(code = 404)
                val range = request.headers["Range"]?.removePrefix("bytes=")?.split('-')?.map { it.toInt() }
                if (range == null || !ranges) return MockResponse.Builder().body(Buffer().write(bytes)).build()
                return MockResponse.Builder().code(206).addHeader("Content-Range", "bytes ${range[0]}-${range[1]}/${bytes.size}")
                    .body(Buffer().write(bytes, range[0], range[1] - range[0] + 1)).build()
            }
        }
        server.start()
    }
    @After fun stop() = server.close()

    private val sample = Sample::class.java.getResourceAsStream("/" + Sample::class.java.name.replace('.', '/') + ".class")!!.readBytes()
    private val real = "# comment\n" + "a".repeat(56) + ".onion:2002 (@x)"
    private val placeholder = "# comment\nplaceholder.onion:8000 (@placeholder)"

    private fun jar(mainnet: String = real, padding: Int = 0) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes) }
            put("padding", kotlin.random.Random(1).nextBytes(padding))
            for (name in listOf("haveno/core/trade/HavenoUtils", "haveno/common/app/Version", "haveno/core/app/HavenoExecutable")) put("$name.class", sample)
            put("xmr_mainnet.seednodes", mainnet.toByteArray())
        }
    }.toByteArray()

    private fun approvals(supported: String = "1.15.0", list: String = "") = Approvals.parse(list, supported, 1)!!
    private fun look(link: String, supported: String = "1.15.0") = runBlocking {
        val base = server.url("").toString().trimEnd('/')
        DaemonRelease(OkHttpClient(), "arm64-v8a", approvals(supported), base, "$base/api").look(base + link, "custom-1")
    }
    private fun problem(link: String, supported: String = "1.15.0") = runCatching { look(link, supported) }.exceptionOrNull().let { assertTrue("$it", it is IOException); it!!.message!! }

    @Test fun `reads constants of a class`() {
        val found = DaemonJar.classConstants(sample)
        assertEquals("Haveno-test", found["DEFAULT_APP_NAME"]); assertEquals(5_000_000_000L, found["LONG"]); assertEquals(0.021, found["MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_TRADITIONAL"])
    }

    @Test fun `every way to link a GitHub release`() {
        files["/o/p/releases/download/v1/daemon-linux-aarch64.jar"] = jar()
        files["/api/repos/o/p/releases/tags/v1"] = """{"tag_name":"v1","assets":[{"name":"daemon-linux-aarch64.jar","browser_download_url":"x","size":${jar().size},"digest":"sha256:${"0f".repeat(32)}"}]}""".toByteArray()
        for (link in listOf("/o/p", "/o/p/", "/o/p.git", "/o/p/releases", "/o/p/releases/latest", "/o/p/releases/tag/v1", "/o/p/releases/download/v1/daemon-linux-x86_64.jar")) {
            val n = look(link)
            assertEquals(link, "Haveno-test", n.dataName); assertFalse(n.test); assertTrue(n.custom)
            assertEquals(Fees(0.001, 0.02, 0.021), n.traditional); assertEquals(Fees(0.001, 0.008, 0.009), n.crypto)
            val file = n.daemon.getValue("arm64-v8a")
            assertTrue(link, file.url.endsWith("/o/p/releases/download/v1/daemon-linux-aarch64.jar")); assertEquals("0f".repeat(32), file.sha256)
        }
        assertEquals("Copy the link of the project or of its release page.", problem("/o"))
        assertEquals("Copy the link of the project or of its release page.", problem("/o/p/issues"))
    }

    @Test fun `without a checksum from GitHub it still works`() {
        files["/o/p/releases/download/v1/daemon-linux-aarch64.jar"] = jar()
        assertNull(look("/o/p").daemon.getValue("arm64-v8a").sha256)
    }

    @Test fun `loads only parts of a large daemon`() {
        files["/o/p/releases/download/v1/daemon-linux-aarch64.jar"] = jar(padding = 20_000_000)
        look("/o/p")
        assertTrue("$requests", requests.size < 10)
    }

    @Test fun `without real seed nodes it is a test network`() {
        files["/o/p/releases/download/v1/daemon-linux-aarch64.jar"] = jar(placeholder)
        assertTrue(look("/o/p").test)
    }

    @Test fun `refuses what cannot work`() {
        val path = "/o/p/releases/download/v1/daemon-linux-aarch64.jar"
        assertTrue(problem("/o/p").startsWith("There is no daemon-linux-aarch64.jar"))
        files[path] = jar()
        assertTrue(problem("/o/p", supported = "1.16.0").startsWith("This network runs Haveno 1.15.0"))
        files[path] = ByteArray(5000)
        assertEquals("The link does not lead to a Haveno daemon.", problem("/o/p"))
        files[path] = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { it.putNextEntry(ZipEntry("x")) } }.toByteArray()
        assertEquals("This file is not a Haveno daemon.", problem("/o/p"))
        ranges = false
        assertTrue(problem("/o/p").startsWith("This server cannot send parts"))
    }

    @Test fun `links to other servers`() {
        // everything on this server that is not below its address counts as another one
        fun other(link: String) = runBlocking { DaemonRelease(OkHttpClient(), "arm64-v8a", approvals(), "http://github.invalid", "http://api.invalid").look(server.url(link).toString(), "custom-1") }
        files["/files/daemon-linux-aarch64.jar"] = jar(); files["/files/my.jar"] = jar()
        for (link in listOf("/files", "/files/", "/files/daemon-linux-x86_64.jar")) assertTrue(other(link).daemon.getValue("arm64-v8a").url.endsWith("/files/daemon-linux-aarch64.jar"))
        assertTrue(other("/files/my.jar?x=1").daemon.getValue("arm64-v8a").url.endsWith("/files/my.jar?x=1"))
        val insecure = runCatching { runBlocking { DaemonRelease(OkHttpClient(), "arm64-v8a", approvals()).look("http://example.org/x", "custom-1") } }.exceptionOrNull()
        assertEquals("Use a link that starts with https://", insecure?.message)
    }

    @Test fun `is the same after saving`() {
        val network = Network("custom-1a", "Müllers \\ = # Netz", true, "Haveno-x", Fees(0.0015, 0.0075, 0.009), Fees(0.0, 0.0, 0.0), "1.15.0",
            mapOf("x86_64" to Download("https://example.org/a.jar", 198661405, null), "arm64-v8a" to Download("https://example.org/b.jar", 5, "ab")), "https://example.org", "1.15.0.1", 1798039251, "-----BEGIN\nkey = x\n", "Haveno")
        assertEquals(network, Network.read(network.write()))
        assertEquals("Müllers \\ = # Netz (Testnet)", network.title)
    }

    @Test fun `refuses names that lead out of its folder`() {
        val good = Network("a", "A", false, "Haveno", Fees(0.0, 0.0, 0.0), Fees(0.0, 0.0, 0.0), "1", emptyMap())
        for (bad in listOf("../x", "a/b", "", "--x", ".")) assertTrue(bad, runCatching { good.copy(dataName = bad) }.isFailure)
        assertTrue(runCatching { good.copy(id = "../settings") }.isFailure)
    }
}
