// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.devziyad.tether.backend.steam

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * A QR code as a square grid of modules, ready to draw (the login screen paints it on a Compose canvas).
 *
 * @property size modules per side, quiet zone included.
 */
public class QrMatrix private constructor(
    public val size: Int,
    private val bits: BooleanArray,
) {
    /** True if the module at ([x], [y]) is dark. */
    public fun dark(
        x: Int,
        y: Int,
    ): Boolean = bits[y * size + x]

    public companion object {
        private const val QUIET_ZONE = 2 // modules; a QR code is usually drawn on white, so a small margin is enough

        /** Encodes [text] with medium error correction. Throws [IllegalArgumentException] if it does not fit. */
        public fun encode(text: String): QrMatrix {
            val hints =
                mapOf(
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN to QUIET_ZONE,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                )
            val m =
                try {
                    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
                } catch (
                    e: com.google.zxing.WriterException,
                ) {
                    throw IllegalArgumentException("Text does not fit in a QR code", e)
                }
            val size = m.width
            return QrMatrix(size, BooleanArray(size * size) { m[it % size, it / size] })
        }
    }
}
