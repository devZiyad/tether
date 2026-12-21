// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class QrMatrixTest {
    /** Draws the matrix like the screen does (dark modules on white, scaled up) and reads it back with ZXing. */
    private fun decode(matrix: QrMatrix): String {
        val scale = 6
        val border = 4
        val side = (matrix.size + 2 * border) * scale
        val pixels =
            IntArray(side * side) { i ->
                val mx = i % side / scale - border
                val my = i / side / scale - border
                val dark = mx in 0 until matrix.size && my in 0 until matrix.size && matrix.dark(mx, my)
                if (dark) BLACK else WHITE
            }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        return QRCodeReader().decode(bitmap).text
    }

    @Test
    fun `a login url survives encoding and decoding`() {
        val url = "https://example.invalid/q/1234567890123456789?clientid=42&steamid=0"
        assertEquals(url, decode(QrMatrix.encode(url)))
    }

    @Test
    fun `different texts give different matrices of a plausible size`() {
        val a = QrMatrix.encode("https://example.invalid/a")
        val b = QrMatrix.encode("https://example.invalid/b-with-a-longer-path-segment-for-a-bigger-code")
        assertTrue(a.size in 21..80 && b.size >= a.size)
        val differs = (0 until a.size).any { x -> (0 until a.size).any { y -> a.dark(x, y) != b.dark(x, y) } }
        assertTrue(differs)
    }

    @Test
    fun `text that cannot fit is refused`() {
        assertFailsWith<IllegalArgumentException> { QrMatrix.encode("x".repeat(10_000)) }
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
