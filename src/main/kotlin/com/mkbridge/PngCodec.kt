package com.mkbridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.roundToInt

private val PNG_SIGNATURE = byteArrayOf(
    0x89.toByte(),
    0x50,
    0x4E,
    0x47,
    0x0D,
    0x0A,
    0x1A,
    0x0A,
)

private const val MAX_PNG_DIMENSION = 4096
private const val MAX_PNG_PIXELS = 4_194_304L

private val ADAM7_X0 = intArrayOf(0, 4, 0, 2, 0, 1, 0)
private val ADAM7_Y0 = intArrayOf(0, 0, 4, 0, 2, 0, 1)
private val ADAM7_DX = intArrayOf(8, 8, 4, 4, 2, 2, 1)
private val ADAM7_DY = intArrayOf(8, 8, 8, 4, 4, 2, 2)

class PixelImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray = IntArray(width * height),
    val hasAlpha: Boolean = true,
) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive: ${width}x${height}" }
        require(pixels.size == width * height) { "Expected ${width * height} pixels, got ${pixels.size}" }
    }

    fun getArgb(x: Int, y: Int): Int {
        if (x !in 0 until width || y !in 0 until height) return 0
        return pixels[y * width + x]
    }

    fun setArgb(x: Int, y: Int, argb: Int) {
        if (x !in 0 until width || y !in 0 until height) return
        pixels[y * width + x] = argb
    }

    fun blendPixel(x: Int, y: Int, srcArgb: Int) {
        if (x !in 0 until width || y !in 0 until height) return
        val sa = (srcArgb ushr 24) and 0xFF
        if (sa == 0) return
        val index = y * width + x
        if (sa == 255) {
            pixels[index] = srcArgb
            return
        }

        val dstArgb = pixels[index]
        val da = (dstArgb ushr 24) and 0xFF
        if (da == 0) {
            pixels[index] = srcArgb
            return
        }

        val sAlpha = sa / 255.0f
        val dAlpha = da / 255.0f
        val outAlpha = sAlpha + dAlpha * (1.0f - sAlpha)
        if (outAlpha <= 0.0f) {
            pixels[index] = 0
            return
        }

        val sr = (srcArgb ushr 16) and 0xFF
        val sg = (srcArgb ushr 8) and 0xFF
        val sb = srcArgb and 0xFF
        val dr = (dstArgb ushr 16) and 0xFF
        val dg = (dstArgb ushr 8) and 0xFF
        val db = dstArgb and 0xFF

        val inv = 1.0f - sAlpha
        val outR = ((sr * sAlpha + dr * dAlpha * inv) / outAlpha).roundToInt().coerceIn(0, 255)
        val outG = ((sg * sAlpha + dg * dAlpha * inv) / outAlpha).roundToInt().coerceIn(0, 255)
        val outB = ((sb * sAlpha + db * dAlpha * inv) / outAlpha).roundToInt().coerceIn(0, 255)
        val outA = (outAlpha * 255.0f).roundToInt().coerceIn(0, 255)
        pixels[index] = (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    fun fillRect(x: Int, y: Int, w: Int, h: Int, argb: Int, alphaBlend: Boolean = false) {
        if (w <= 0 || h <= 0) return
        val x0 = maxOf(0, x)
        val y0 = maxOf(0, y)
        val x1 = minOf(width, x + w)
        val y1 = minOf(height, y + h)
        if (x0 >= x1 || y0 >= y1) return

        val alpha = (argb ushr 24) and 0xFF
        if (!alphaBlend || alpha == 255) {
            for (py in y0 until y1) {
                val rowStart = py * width
                for (px in x0 until x1) {
                    pixels[rowStart + px] = argb
                }
            }
        } else {
            for (py in y0 until y1) {
                for (px in x0 until x1) {
                    blendPixel(px, py, argb)
                }
            }
        }
    }

    fun blitNearest(
        src: PixelImage,
        dstX: Int,
        dstY: Int,
        dstW: Int,
        dstH: Int,
        srcX: Int = 0,
        srcY: Int = 0,
        srcW: Int = src.width,
        srcH: Int = src.height,
        alphaBlend: Boolean = false,
    ) {
        if (dstW <= 0 || dstH <= 0 || srcW <= 0 || srcH <= 0) return
        for (dy in 0 until dstH) {
            val outY = dstY + dy
            if (outY !in 0 until height) continue
            val sy = (srcY + (dy * srcH) / dstH).coerceIn(0, src.height - 1)
            for (dx in 0 until dstW) {
                val outX = dstX + dx
                if (outX !in 0 until width) continue
                val sx = (srcX + (dx * srcW) / dstW).coerceIn(0, src.width - 1)
                val pixel = src.getArgb(sx, sy)
                if (alphaBlend) {
                    blendPixel(outX, outY, pixel)
                } else {
                    pixels[outY * width + outX] = pixel
                }
            }
        }
    }
}

internal fun encodePng(image: PixelImage): ByteArray {
    val byteOut = ByteArrayOutputStream(image.width * image.height + 128)
    byteOut.write(PNG_SIGNATURE)

    val ihdr = ByteArrayOutputStream(13).apply {
        DataOutputStream(this).use { out ->
            out.writeInt(image.width)
            out.writeInt(image.height)
            out.writeByte(8) // bit depth
            out.writeByte(6) // color type: RGBA
            out.writeByte(0) // compression
            out.writeByte(0) // filter
            out.writeByte(0) // interlace: none
        }
    }.toByteArray()
    writeChunk(byteOut, "IHDR", ihdr)

    val idatRaw = ByteArrayOutputStream()
    DeflaterOutputStream(idatRaw).use { deflater ->
        val row = ByteArray(1 + image.width * 4)
        for (y in 0 until image.height) {
            row[0] = 0
            val base = y * image.width
            var offset = 1
            for (x in 0 until image.width) {
                val argb = image.pixels[base + x]
                row[offset++] = ((argb ushr 16) and 0xFF).toByte()
                row[offset++] = ((argb ushr 8) and 0xFF).toByte()
                row[offset++] = (argb and 0xFF).toByte()
                row[offset++] = ((argb ushr 24) and 0xFF).toByte()
            }
            deflater.write(row)
        }
    }
    writeChunk(byteOut, "IDAT", idatRaw.toByteArray())
    writeChunk(byteOut, "IEND", ByteArray(0))
    return byteOut.toByteArray()
}

private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
    val typeBytes = type.toByteArray(Charsets.US_ASCII)
    val crc = CRC32().apply {
        update(typeBytes)
        update(data)
    }.value

    DataOutputStream(out).apply {
        writeInt(data.size)
        write(typeBytes)
        write(data)
        writeInt(crc.toInt())
        flush()
    }
}

internal fun decodePng(bytes: ByteArray): PixelImage? {
    if (bytes.size < PNG_SIGNATURE.size) return null
    for (i in PNG_SIGNATURE.indices) {
        if (bytes[i] != PNG_SIGNATURE[i]) return null
    }

    return try {
        val stream = DataInputStream(ByteArrayInputStream(bytes, PNG_SIGNATURE.size, bytes.size - PNG_SIGNATURE.size))
        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = -1
        var interlace = 0
        var sawIhdr = false
        var plte: ByteArray? = null
        var trns: ByteArray? = null
        val idat = ByteArrayOutputStream()

        while (true) {
            val length = try {
                stream.readInt()
            } catch (_: EOFException) {
                break
            }
            if (length < 0 || length > stream.available()) return null
            val typeBytes = ByteArray(4)
            stream.readFully(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val data = ByteArray(length)
            stream.readFully(data)
            stream.readInt() // CRC

            when (type) {
                "IHDR" -> {
                    if (sawIhdr || length != 13) return null
                    val ihdr = DataInputStream(ByteArrayInputStream(data))
                    width = ihdr.readInt()
                    height = ihdr.readInt()
                    bitDepth = ihdr.readUnsignedByte()
                    colorType = ihdr.readUnsignedByte()
                    val compression = ihdr.readUnsignedByte()
                    val filter = ihdr.readUnsignedByte()
                    interlace = ihdr.readUnsignedByte()

                    if (width !in 1..MAX_PNG_DIMENSION || height !in 1..MAX_PNG_DIMENSION) return null
                    if (width.toLong() * height.toLong() > MAX_PNG_PIXELS) return null
                    if (compression != 0 || filter != 0 || interlace !in 0..1) return null
                    if (!isSupportedColorAndDepth(colorType, bitDepth)) return null
                    sawIhdr = true
                }
                "PLTE" -> {
                    if (!sawIhdr || length == 0 || length % 3 != 0 || length > 256 * 3) return null
                    plte = data
                }
                "tRNS" -> {
                    if (!sawIhdr) return null
                    trns = data
                }
                "IDAT" -> {
                    if (!sawIhdr) return null
                    idat.write(data)
                }
                "IEND" -> break
            }
        }

        if (!sawIhdr || idat.size() == 0) return null
        if (colorType == 3 && plte == null) return null

        val channels = channelsForColorType(colorType)
        val bppBits = channels * bitDepth
        val filterBpp = maxOf(1, (bppBits + 7) / 8)
        val expectedBytes = expectedRawLength(width, height, interlace, bppBits) ?: return null
        val rawData = inflateBounded(idat.toByteArray(), expectedBytes) ?: return null

        val pixels = IntArray(width * height)
        var offset = 0

        val passCount = if (interlace == 0) 1 else 7
        for (pass in 0 until passCount) {
            val x0 = if (interlace == 0) 0 else ADAM7_X0[pass]
            val y0 = if (interlace == 0) 0 else ADAM7_Y0[pass]
            val dx = if (interlace == 0) 1 else ADAM7_DX[pass]
            val dy = if (interlace == 0) 1 else ADAM7_DY[pass]
            if (width <= x0 || height <= y0) continue

            val passWidth = (width - x0 - 1) / dx + 1
            val passHeight = (height - y0 - 1) / dy + 1
            val scanlineBytes = (passWidth * bppBits + 7) / 8
            var prevRow = ByteArray(scanlineBytes)
            var currRow = ByteArray(scanlineBytes)

            for (py in 0 until passHeight) {
                if (offset + 1 + scanlineBytes > rawData.size) return null
                val filterType = rawData[offset++].toInt() and 0xFF
                System.arraycopy(rawData, offset, currRow, 0, scanlineBytes)
                offset += scanlineBytes

                if (!unfilterScanline(filterType, currRow, prevRow, filterBpp)) return null

                val destY = y0 + py * dy
                val rowBase = destY * width
                for (px in 0 until passWidth) {
                    val destX = x0 + px * dx
                    pixels[rowBase + destX] = decodeSample(currRow, px, colorType, bitDepth, plte, trns)
                }

                val swap = prevRow
                prevRow = currRow
                currRow = swap
            }
        }

        val hasAlpha = colorType == 4 || colorType == 6 || trns != null
        PixelImage(width, height, pixels, hasAlpha)
    } catch (_: Exception) {
        null
    }
}

private fun isSupportedColorAndDepth(colorType: Int, bitDepth: Int): Boolean = when (colorType) {
    0 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8 || bitDepth == 16
    2 -> bitDepth == 8 || bitDepth == 16
    3 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8
    4 -> bitDepth == 8 || bitDepth == 16
    6 -> bitDepth == 8 || bitDepth == 16
    else -> false
}

private fun channelsForColorType(colorType: Int): Int = when (colorType) {
    0, 3 -> 1
    2 -> 3
    4 -> 2
    6 -> 4
    else -> 1
}

private fun expectedRawLength(width: Int, height: Int, interlace: Int, bppBits: Int): Int? {
    var total = 0L
    if (interlace == 0) {
        val scanlineBytes = (width.toLong() * bppBits + 7L) / 8L
        total = height.toLong() * (1L + scanlineBytes)
    } else {
        for (pass in 0 until 7) {
            val x0 = ADAM7_X0[pass]
            val y0 = ADAM7_Y0[pass]
            if (width <= x0 || height <= y0) continue
            val pw = (width - x0 - 1) / ADAM7_DX[pass] + 1
            val ph = (height - y0 - 1) / ADAM7_DY[pass] + 1
            val scanlineBytes = (pw.toLong() * bppBits + 7L) / 8L
            total += ph.toLong() * (1L + scanlineBytes)
        }
    }
    return if (total in 1L..33_554_432L) total.toInt() else null
}

private fun inflateBounded(compressed: ByteArray, expectedBytes: Int): ByteArray? {
    val out = ByteArrayOutputStream(expectedBytes)
    val buffer = ByteArray(4096)
    InflaterInputStream(ByteArrayInputStream(compressed)).use { inflater ->
        while (true) {
            val read = inflater.read(buffer)
            if (read <= 0) break
            if (out.size() + read > expectedBytes) return null
            out.write(buffer, 0, read)
        }
    }
    val result = out.toByteArray()
    return if (result.size >= expectedBytes) result else null
}

private fun unfilterScanline(
    filterType: Int,
    curr: ByteArray,
    prev: ByteArray,
    bpp: Int,
): Boolean {
    when (filterType) {
        0 -> Unit
        1 -> {
            for (i in bpp until curr.size) {
                val a = curr[i - bpp].toInt() and 0xFF
                curr[i] = (((curr[i].toInt() and 0xFF) + a) and 0xFF).toByte()
            }
        }
        2 -> {
            for (i in curr.indices) {
                val b = prev[i].toInt() and 0xFF
                curr[i] = (((curr[i].toInt() and 0xFF) + b) and 0xFF).toByte()
            }
        }
        3 -> {
            for (i in curr.indices) {
                val a = if (i >= bpp) curr[i - bpp].toInt() and 0xFF else 0
                val b = prev[i].toInt() and 0xFF
                curr[i] = (((curr[i].toInt() and 0xFF) + ((a + b) ushr 1)) and 0xFF).toByte()
            }
        }
        4 -> {
            for (i in curr.indices) {
                val a = if (i >= bpp) curr[i - bpp].toInt() and 0xFF else 0
                val b = prev[i].toInt() and 0xFF
                val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
                val p = paethPredictor(a, b, c)
                curr[i] = (((curr[i].toInt() and 0xFF) + p) and 0xFF).toByte()
            }
        }
        else -> return false
    }
    return true
}

private fun paethPredictor(a: Int, b: Int, c: Int): Int {
    val p = a + b - c
    val pa = abs(p - a)
    val pb = abs(p - b)
    val pc = abs(p - c)
    return when {
        pa <= pb && pa <= pc -> a
        pb <= pc -> b
        else -> c
    }
}

private fun readSubByteSample(row: ByteArray, index: Int, bitDepth: Int): Int {
    val bitPos = index * bitDepth
    val byteIdx = bitPos ushr 3
    val shift = 8 - bitDepth - (bitPos and 7)
    val mask = (1 shl bitDepth) - 1
    return ((row[byteIdx].toInt() and 0xFF) ushr shift) and mask
}

private fun decodeSample(
    row: ByteArray,
    px: Int,
    colorType: Int,
    bitDepth: Int,
    plte: ByteArray?,
    trns: ByteArray?,
): Int = when (colorType) {
    0 -> {
        val raw = when {
            bitDepth < 8 -> readSubByteSample(row, px, bitDepth)
            bitDepth == 8 -> row[px].toInt() and 0xFF
            else -> ((row[px * 2].toInt() and 0xFF) shl 8) or (row[px * 2 + 1].toInt() and 0xFF)
        }
        val gray = when {
            bitDepth < 8 -> (raw * 255) / ((1 shl bitDepth) - 1)
            bitDepth == 8 -> raw
            else -> raw ushr 8
        }
        val transparent = trns != null && trns.size >= 2 &&
            raw == (((trns[0].toInt() and 0xFF) shl 8) or (trns[1].toInt() and 0xFF))
        val alpha = if (transparent) 0 else 255
        (alpha shl 24) or (gray shl 16) or (gray shl 8) or gray
    }
    2 -> {
        val rRaw: Int
        val gRaw: Int
        val bRaw: Int
        val r8: Int
        val g8: Int
        val b8: Int
        if (bitDepth == 8) {
            val o = px * 3
            rRaw = row[o].toInt() and 0xFF
            gRaw = row[o + 1].toInt() and 0xFF
            bRaw = row[o + 2].toInt() and 0xFF
            r8 = rRaw
            g8 = gRaw
            b8 = bRaw
        } else {
            val o = px * 6
            rRaw = ((row[o].toInt() and 0xFF) shl 8) or (row[o + 1].toInt() and 0xFF)
            gRaw = ((row[o + 2].toInt() and 0xFF) shl 8) or (row[o + 3].toInt() and 0xFF)
            bRaw = ((row[o + 4].toInt() and 0xFF) shl 8) or (row[o + 5].toInt() and 0xFF)
            r8 = rRaw ushr 8
            g8 = gRaw ushr 8
            b8 = bRaw ushr 8
        }
        val transparent = trns != null && trns.size >= 6 &&
            rRaw == (((trns[0].toInt() and 0xFF) shl 8) or (trns[1].toInt() and 0xFF)) &&
            gRaw == (((trns[2].toInt() and 0xFF) shl 8) or (trns[3].toInt() and 0xFF)) &&
            bRaw == (((trns[4].toInt() and 0xFF) shl 8) or (trns[5].toInt() and 0xFF))
        val alpha = if (transparent) 0 else 255
        (alpha shl 24) or (r8 shl 16) or (g8 shl 8) or b8
    }
    3 -> {
        val idx = if (bitDepth < 8) readSubByteSample(row, px, bitDepth) else (row[px].toInt() and 0xFF)
        val palette = plte!!
        if (idx * 3 + 2 >= palette.size) {
            0
        } else {
            val r = palette[idx * 3].toInt() and 0xFF
            val g = palette[idx * 3 + 1].toInt() and 0xFF
            val b = palette[idx * 3 + 2].toInt() and 0xFF
            val alpha = if (trns != null && idx < trns.size) trns[idx].toInt() and 0xFF else 255
            (alpha shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    4 -> {
        val gray: Int
        val alpha: Int
        if (bitDepth == 8) {
            val o = px * 2
            gray = row[o].toInt() and 0xFF
            alpha = row[o + 1].toInt() and 0xFF
        } else {
            val o = px * 4
            gray = row[o].toInt() and 0xFF
            alpha = row[o + 2].toInt() and 0xFF
        }
        (alpha shl 24) or (gray shl 16) or (gray shl 8) or gray
    }
    6 -> {
        val o = px * if (bitDepth == 8) 4 else 8
        val step = if (bitDepth == 8) 1 else 2
        val r = row[o].toInt() and 0xFF
        val g = row[o + step].toInt() and 0xFF
        val b = row[o + step * 2].toInt() and 0xFF
        val a = row[o + step * 3].toInt() and 0xFF
        (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    else -> 0
}
