package com.videotool

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Decodes any audio (or the audio track of a video) the phone can play into a 16-bit PCM WAV file. */
fun decodeToWav(
    ctx: Context,
    uri: Uri,
    startUs: Long,
    endUs: Long,
    out: File,
    onProgress: (Float) -> Unit,
    isCancelled: () -> Boolean,
): Boolean {
    val ex = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        ex.setDataSource(ctx, uri, null)
        var track = -1
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("audio/")) { track = i; break }
        }
        if (track < 0) return false
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return false
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val c = MediaCodec.createDecoderByType(mime)
        codec = c
        c.configure(fmt, null, null, 0)
        c.start()
        if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        RandomAccessFile(out, "rw").use { raf ->
            raf.setLength(0)
            raf.write(ByteArray(44))
            var dataBytes = 0L
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            val span = max(1L, endUs - startUs).toFloat()
            while (!outDone) {
                if (isCancelled()) return false
                if (!inDone) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = c.getInputBuffer(ii) ?: return false
                        val n = ex.readSampleData(buf, 0)
                        val t = ex.sampleTime
                        if (n < 0 || t > endUs) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, t, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = c.getOutputBuffer(oi)
                    var off = info.offset
                    var len = info.size
                    if (ob != null && len > 0) {
                        if (info.presentationTimeUs < startUs) {
                            val skipFrames = ((startUs - info.presentationTimeUs) * rate / 1_000_000L).toInt()
                            val skip = min(len, skipFrames * channels * 2)
                            off += skip
                            len -= skip
                        }
                        if (len > 0) {
                            val arr = ByteArray(len)
                            ob.limit(info.offset + info.size)
                            ob.position(off)
                            ob.get(arr)
                            raf.write(arr)
                            dataBytes += len
                        }
                    }
                    onProgress(((info.presentationTimeUs - startUs) / span).coerceIn(0f, 1f))
                    c.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = c.outputFormat
                    if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
            }
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt())
            hdr.put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            hdr.putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
            hdr.putShort((channels * 2).toShort()).putShort(16)
            hdr.put("data".toByteArray()).putInt(dataBytes.toInt())
            raf.seek(0)
            raf.write(hdr.array())
        }
        return true
    } catch (e: Exception) {
        return false
    } finally {
        try { codec?.stop() } catch (e: Exception) { }
        try { codec?.release() } catch (e: Exception) { }
        try { ex.release() } catch (e: Exception) { }
    }
}
