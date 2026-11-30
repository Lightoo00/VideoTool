package com.videotool

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.max

const val GIF_MAX_SECONDS = 20

private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

/** GIF LZW writer (variable code size, 8-bit palette). */
private class GifLzw(private val os: OutputStream) {
    private val block = ByteArray(255)
    private var blockLen = 0
    private var cur = 0
    private var curBits = 0
    private var codeSize = 9
    private var next = 258

    private fun flushBlock() {
        if (blockLen > 0) {
            os.write(blockLen)
            os.write(block, 0, blockLen)
            blockLen = 0
        }
    }

    private fun putByte(b: Int) {
        block[blockLen++] = b.toByte()
        if (blockLen == 255) flushBlock()
    }

    private fun emit(code: Int) {
        cur = cur or (code shl curBits)
        curBits += codeSize
        while (curBits >= 8) {
            putByte(cur and 0xFF)
            cur = cur ushr 8
            curBits -= 8
        }
    }

    fun encode(pixels: ByteArray) {
        val clear = 256
        val eoi = 257
        val hSize = 16384
        val keys = IntArray(hSize) { -1 }
        val vals = IntArray(hSize)
        os.write(8)
        codeSize = 9
        next = 258
        emit(clear)
        var prefix = pixels[0].toInt() and 0xFF
        for (i in 1 until pixels.size) {
            val c = pixels[i].toInt() and 0xFF
            val key = (prefix shl 8) or c
            var h = (key * 40503) and (hSize - 1)
            var found = -1
            while (keys[h] != -1) {
                if (keys[h] == key) { found = vals[h]; break }
                h = (h + 1) and (hSize - 1)
            }
            if (found >= 0) {
                prefix = found
            } else {
                emit(prefix)
                if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
                if (next < 4096) {
                    keys[h] = key
                    vals[h] = next
                    next++
                } else {
                    emit(clear)
                    java.util.Arrays.fill(keys, -1)
                    codeSize = 9
                    next = 258
                }
                prefix = c
            }
        }
        emit(prefix)
        if (next > (1 shl codeSize) - 1 && codeSize < 12) codeSize++
        emit(eoi)
        if (curBits > 0) { putByte(cur and 0xFF); cur = 0; curBits = 0 }
        flushBlock()
        os.write(0)
    }
}

/** Turns a part of a video into an animated GIF (10 fps, fixed 256-colour palette with dithering). */
fun videoToGif(
    ctx: Context,
    uri: Uri,
    startUs: Long,
    endUs: Long,
    targetWidth: Int,
    out: File,
    onProgress: (Float) -> Unit,
    isCancelled: () -> Boolean,
): Boolean {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(ctx, uri)
        var w0 = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return false
        var h0 = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return false
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) { val t = w0; w0 = h0; h0 = t }
        val w = minOf(targetWidth, w0) and 1.inv()
        val h = (w.toLong() * h0 / w0).toInt() and 1.inv()
        if (w < 2 || h < 2) return false

        val fps = 10
        val spanUs = minOf(endUs - startUs, GIF_MAX_SECONDS * 1_000_000L)
        val frames = max(1, (spanUs * fps / 1_000_000L).toInt())
        val delayCs = 100 / fps

        BufferedOutputStream(out.outputStream(), 1 shl 16).use { os ->
            os.write("GIF89a".toByteArray())
            os.write(byteArrayOf((w and 255).toByte(), (w shr 8).toByte(), (h and 255).toByte(), (h shr 8).toByte()))
            os.write(0xF7)
            os.write(0)
            os.write(0)
            // palette: 3 bits red, 3 bits green, 2 bits blue
            for (i in 0 until 256) {
                os.write((i shr 5) * 255 / 7)
                os.write(((i shr 2) and 7) * 255 / 7)
                os.write((i and 3) * 255 / 3)
            }
            os.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
            os.write("NETSCAPE2.0".toByteArray())
            os.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))

            val px = IntArray(w * h)
            val idx = ByteArray(w * h)
            for (f in 0 until frames) {
                if (isCancelled()) return false
                val tUs = startUs + f * 1_000_000L / fps
                var bmp: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
                    r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
                } else {
                    r.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                }
                if (bmp == null) continue
                if (bmp.width != w || bmp.height != h) {
                    val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
                    if (scaled !== bmp) bmp.recycle()
                    bmp = scaled
                }
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val p = px[y * w + x]
                        val d = (BAYER[(y and 3) * 4 + (x and 3)] - 8) * 2
                        val rr = (((p shr 16) and 255) + d).coerceIn(0, 255)
                        val gg = (((p shr 8) and 255) + d).coerceIn(0, 255)
                        val bb = ((p and 255) + d).coerceIn(0, 255)
                        idx[y * w + x] = (((rr shr 5) shl 5) or ((gg shr 5) shl 2) or (bb shr 6)).toByte()
                    }
                }
                os.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04, (delayCs and 255).toByte(), (delayCs shr 8).toByte(), 0x00, 0x00))
                os.write(0x2C)
                os.write(byteArrayOf(0, 0, 0, 0, (w and 255).toByte(), (w shr 8).toByte(), (h and 255).toByte(), (h shr 8).toByte(), 0))
                GifLzw(os).encode(idx)
                onProgress((f + 1f) / frames)
            }
            os.write(0x3B)
        }
        return true
    } catch (e: Exception) {
        return false
    } catch (e: OutOfMemoryError) {
        return false
    } finally {
        try { r.release() } catch (_: Exception) { }
    }
}
