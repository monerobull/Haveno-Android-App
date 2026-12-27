package haveno.mobile.app.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ScanTest {
    private val link = "monero:44AFFq5kSiGBoZ4NMDwYtN18obc8AemS33DBLWs3H7otXft3XjrpDtQGv7SqSsaBYBb98uNbr2VBBEt7f2wfn3RVGQBEP3A?tx_amount=0.25"

    /** A camera picture of a code: turned, small in the frame, noisy, unevenly lit, with padded rows. */
    private fun picture(degrees: Int, dark: Boolean = false, rowLength: Int = 1344): ByteArray {
        val code = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0)
        val random = Random(1); val scale = 8.0; val a = Math.toRadians(degrees.toDouble())
        return ByteArray(rowLength * 720) { i ->
            val dx = i % rowLength - 640.0; val dy = i / rowLength - 360.0
            val x = Math.floorDiv(((dx * cos(a) + dy * sin(a)) / scale + code.width / 2.0).times(1000).toInt(), 1000)
            val y = Math.floorDiv(((-dx * sin(a) + dy * cos(a)) / scale + code.height / 2.0).times(1000).toInt(), 1000)
            val black = x in 0 until code.width && y in 0 until code.height && code[x, y]
            (if (black != dark) 50 else 170).plus(random.nextInt(-20, 20)).plus(i % rowLength / 40).coerceIn(0, 255).toByte()
        }
    }

    @Test fun `reads a code in any position`() {
        for (degrees in listOf(0, 20, 90, 180, 270)) assertEquals("$degrees", link, readQr(picture(degrees), 1344, 1280, 720))
    }
    @Test fun `reads a light code on a dark ground`() = assertEquals(link, readQr(picture(0, dark = true), 1344, 1280, 720))
    @Test fun `finds nothing in noise`() = assertNull(readQr(Random(2).nextBytes(1280 * 720), 1280, 1280, 720))
}
