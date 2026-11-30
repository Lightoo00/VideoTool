package com.videotool

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun opusSupported(): Boolean = Build.VERSION.SDK_INT >= 29 && hasEncoder("audio/opus")

/** Streaming linear resampler for interleaved 16-bit PCM. */
private class Resampler(inRate: Int, outRate: Int, private val ch: Int) {
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0
    private var prev: ShortArray? = null

    fun process(block: ShortArray, frames: Int): ShortArray {
        if (frames == 0) return ShortArray(0)
        val p = prev ?: ShortArray(ch) { block[it] }
        val out = ArrayList<Short>()
        // index 0 = previous frame, 1..frames = current block
        fun s(idx: Int, c: Int): Int = if (idx == 0) p[c].toInt() else block[(idx - 1) * ch + c].toInt()
        while (pos.toInt() + 1 <= frames) {
            val i = pos.toInt()
            val fr = pos - i
            for (c in 0 until ch) {
                val a = s(i, c)
                val b = s(i + 1, c)
                out.add((a + (b - a) * fr).toInt().toShort())
            }
            pos += step
        }
        pos -= frames
        prev = ShortArray(ch) { block[(frames - 1) * ch + it] }
        return out.toShortArray()
    }
}

/** Encodes a 16-bit WAV (from decodeToWav) to an OGG Opus file. Needs Android 10+ and an Opus encoder. */
fun wavToOpus(
    wav: File,
    out: File,
    kbps: Int,
    onProgress: (Float) -> Unit,
    isCancelled: () -> Boolean,
): Boolean {
    if (Build.VERSION.SDK_INT < 29) return false
    var codec: MediaCodec? = null
    var muxer: MediaMuxer? = null
    var muxStarted = false
    var ok = false
    try {
        RandomAccessFile(wav, "r").use { r ->
            val hdr = ByteArray(44)
            r.readFully(hdr)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val inCh = bb.getShort(22).toInt()
            val inRate = bb.getInt(24)
            if (inCh <= 0 || inRate <= 0) return false
            val outCh = if (inCh >= 2) 2 else 1
            val total = r.length() - 44
            val inFrameBytes = inCh * 2
            val rs = if (inRate != 48000) Resampler(inRate, 48000, outCh) else null

            val fmt = MediaFormat.createAudioFormat("audio/opus", 48000, outCh)
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            val c = MediaCodec.createEncoderByType("audio/opus")
            codec = c
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            val m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            muxer = m
            var track = -1

            val readBuf = ByteArray(inFrameBytes * 4096)
            var readTotal = 0L
            var pending = ByteArray(0)   // already converted 48k PCM waiting for the encoder
            var pendingPos = 0
            var inputDone = false
            var samplesFed = 0L
            val info = MediaCodec.BufferInfo()
            var outDone = false

            fun refill() {
                if (readTotal >= total) return
                val want = minOf(readBuf.size.toLong(), total - readTotal).toInt()
                val got = r.read(readBuf, 0, want)
                if (got <= 0) { readTotal = total; return }
                readTotal += got
                val frames = got / inFrameBytes
                val sb = ByteBuffer.wrap(readBuf, 0, frames * inFrameBytes).order(ByteOrder.LITTLE_ENDIAN)
                val conv = ShortArray(frames * outCh)
                for (f in 0 until frames) {
                    if (inCh == outCh) {
                        for (k in 0 until outCh) conv[f * outCh + k] = sb.getShort()
                    } else if (outCh == 1) {
                        var sum = 0
                        for (k in 0 until inCh) sum += sb.getShort().toInt()
                        conv[f] = (sum / inCh).toShort()
                    } else {
                        val l = sb.getShort()
                        val rr = sb.getShort()
                        for (k in 2 until inCh) sb.getShort()
                        conv[f * 2] = l
                        conv[f * 2 + 1] = rr
                    }
                }
                val res = rs?.process(conv, frames) ?: conv
                val bytes = ByteBuffer.allocate(res.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (v in res) bytes.putShort(v)
                val left = pending.size - pendingPos
                val merged = ByteArray(left + bytes.capacity())
                System.arraycopy(pending, pendingPos, merged, 0, left)
                System.arraycopy(bytes.array(), 0, merged, left, bytes.capacity())
                pending = merged
                pendingPos = 0
            }

            while (!outDone) {
                if (isCancelled()) return false
                if (!inputDone) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = c.getInputBuffer(ii) ?: return false
                        ib.clear()
                        if (pending.size - pendingPos == 0) refill()
                        val avail = pending.size - pendingPos
                        if (avail == 0 && readTotal >= total) {
                            c.queueInputBuffer(ii, 0, 0, samplesFed * 1_000_000L / 48000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else if (avail > 0) {
                            val n = minOf(ib.capacity(), avail)
                            ib.put(pending, pendingPos, n)
                            pendingPos += n
                            c.queueInputBuffer(ii, 0, n, samplesFed * 1_000_000L / 48000, 0)
                            samplesFed += n / (2 * outCh)
                        } else {
                            c.queueInputBuffer(ii, 0, 0, 0, 0)
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = m.addTrack(c.outputFormat)
                        m.start()
                        muxStarted = true
                    }
                    oi >= 0 -> {
                        val ob = c.getOutputBuffer(oi)
                        if (ob != null && info.size > 0 && muxStarted &&
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            m.writeSampleData(track, ob, info)
                        }
                        c.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    }
                }
                if (total > 0) onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
            }
            ok = muxStarted
        }
    } catch (e: Exception) {
        ok = false
    } finally {
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        if (muxStarted) {
            try { muxer?.stop() } catch (_: Exception) { ok = false }
        }
        try { muxer?.release() } catch (_: Exception) { }
    }
    if (!ok) out.delete()
    return ok
}
