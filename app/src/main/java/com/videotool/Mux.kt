package com.videotool

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** Container the Android MediaMuxer can write for a given source extension. */
data class MuxTarget(val format: Int, val ext: String, val mime: String)

/**
 * Picks the output container that matches the source file, so a trim keeps the same format.
 * Returns null when Android cannot write that container (mp3, flac, mkv with H.264 ...).
 */
fun muxTargetFor(ext0: String, hasVideo: Boolean): MuxTarget? {
    val sdk = Build.VERSION.SDK_INT
    return when (ext0.lowercase()) {
        "mp4", "m4v", "mov" ->
            if (hasVideo) MuxTarget(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "mp4", "video/mp4")
            else MuxTarget(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "m4a", "audio/mp4")
        "m4a" -> MuxTarget(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "m4a", "audio/mp4")
        "3gp", "3gpp" ->
            if (sdk >= 26) MuxTarget(
                MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP, "3gp",
                if (hasVideo) "video/3gpp" else "audio/3gpp"
            ) else null
        "webm", "mkv" ->
            MuxTarget(MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM, "webm", if (hasVideo) "video/webm" else "audio/webm")
        "ogg", "oga", "opus" ->
            if (sdk >= 29) MuxTarget(
                MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                if (ext0.lowercase() == "opus") "opus" else "ogg", "audio/ogg"
            ) else null
        else -> null
    }
}

fun extFromMime(mime: String?): String = when (mime?.lowercase()) {
    "video/mp4" -> "mp4"
    "video/3gpp" -> "3gp"
    "video/webm" -> "webm"
    "video/x-matroska" -> "mkv"
    "video/quicktime" -> "mov"
    "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
    "audio/mpeg", "audio/mp3" -> "mp3"
    "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
    "audio/ogg", "application/ogg" -> "ogg"
    "audio/aac" -> "aac"
    "audio/flac" -> "flac"
    else -> ""
}

/**
 * Copies the audio/video tracks between [startUs] and [endUs] into a new file WITHOUT re-encoding.
 * Quality is untouched. The video starts at the nearest key-frame at or before [startUs].
 * Returns false when this container / codec combination is not supported by the device.
 */
fun muxCopy(
    ctx: Context,
    uri: Uri,
    startUs: Long,
    endUs: Long,
    out: File,
    target: MuxTarget,
    onProgress: (Float) -> Unit,
    isCancelled: () -> Boolean,
): Boolean {
    val ex = MediaExtractor()
    var muxer: MediaMuxer? = null
    var started = false
    var ok = false
    try {
        ex.setDataSource(ctx, uri, null)
        var videoTrack = -1
        val trackMap = HashMap<Int, Int>()
        var maxIn = 0
        muxer = MediaMuxer(out.absolutePath, target.format)

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, uri)
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 180 || rot == 270) muxer.setOrientationHint(rot)
        } catch (_: Exception) {
        } finally {
            try { retriever.release() } catch (_: Exception) { }
        }

        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: continue
            val isV = m.startsWith("video/")
            val isA = m.startsWith("audio/")
            if (!isV && !isA) continue
            if (isV && videoTrack < 0) videoTrack = i
            trackMap[i] = muxer.addTrack(f)
            ex.selectTrack(i)
            if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxIn = max(maxIn, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
        }
        if (trackMap.isEmpty()) return false

        var base = startUs
        if (videoTrack >= 0 && startUs > 0) {
            val e2 = MediaExtractor()
            try {
                e2.setDataSource(ctx, uri, null)
                e2.selectTrack(videoTrack)
                e2.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val t = e2.sampleTime
                if (t >= 0) base = t
            } finally {
                try { e2.release() } catch (_: Exception) { }
            }
        }
        if (base > 0) ex.seekTo(base, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        muxer.start()
        started = true

        val buf = ByteBuffer.allocate(max(maxIn, 8 shl 20))
        val info = MediaCodec.BufferInfo()
        val finished = HashSet<Int>()
        val span = max(1L, endUs - base).toFloat()
        var wrote = false
        var lastReport = -1
        while (true) {
            if (isCancelled()) return false
            val ti = ex.sampleTrackIndex
            if (ti < 0) break
            val t = ex.sampleTime
            val mt = trackMap[ti]
            if (mt == null) { ex.advance(); continue }
            if (t > endUs) {
                finished.add(ti)
                if (finished.size >= trackMap.size || t > endUs + 5_000_000L) break
                ex.advance()
                continue
            }
            if (t < base) { ex.advance(); continue }
            buf.clear()
            val n = ex.readSampleData(buf, 0)
            if (n < 0) break
            val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            info.set(0, n, max(0L, t - base), flags)
            muxer.writeSampleData(mt, buf, info)
            wrote = true
            val pct = (((t - base) / span).coerceIn(0f, 1f) * 100).toInt()
            if (pct != lastReport) { lastReport = pct; onProgress(pct / 100f) }
            ex.advance()
        }
        ok = wrote
    } catch (e: Exception) {
        ok = false
    } finally {
        if (started) {
            try { muxer?.stop() } catch (e: Exception) { ok = false }
        }
        try { muxer?.release() } catch (_: Exception) { }
        try { ex.release() } catch (_: Exception) { }
    }
    if (!ok) out.delete()
    return ok
}

/** Wraps the raw AAC frames of an M4A file in ADTS headers -> a standalone .aac file. */
fun m4aToAdts(src: File, out: File, isCancelled: () -> Boolean): Boolean {
    val ex = MediaExtractor()
    try {
        ex.setDataSource(src.absolutePath)
        var track = -1
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
        }
        if (track < 0) return false
        ex.selectTrack(track)
        val csd = ex.getTrackFormat(track).getByteBuffer("csd-0") ?: return false
        if (csd.limit() < 2) return false
        val b0 = csd.get(0).toInt() and 0xFF
        val b1 = csd.get(1).toInt() and 0xFF
        val obj = (b0 shr 3).let { if (it in 1..4) it else 2 }
        val freqIdx = ((b0 and 7) shl 1) or (b1 shr 7)
        val ch = (b1 shr 3) and 15
        out.outputStream().buffered().use { os ->
            val buf = ByteBuffer.allocate(1 shl 20)
            val hdr = ByteArray(7)
            while (true) {
                if (isCancelled()) return false
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val len = n + 7
                hdr[0] = 0xFF.toByte()
                hdr[1] = 0xF1.toByte()
                hdr[2] = (((obj - 1) shl 6) or (freqIdx shl 2) or (ch shr 2)).toByte()
                hdr[3] = (((ch and 3) shl 6) or (len shr 11)).toByte()
                hdr[4] = ((len shr 3) and 0xFF).toByte()
                hdr[5] = (((len and 7) shl 5) or 0x1F).toByte()
                hdr[6] = 0xFC.toByte()
                os.write(hdr)
                val arr = ByteArray(n)
                buf.limit(n)
                buf.position(0)
                buf.get(arr, 0, n)
                os.write(arr)
                ex.advance()
            }
        }
        return true
    } catch (e: Exception) {
        return false
    } finally {
        try { ex.release() } catch (_: Exception) { }
    }
}

/** 80-bit IEEE extended float for the AIFF sample-rate field. */
private fun ieee80(rate: Int): ByteArray {
    val exp = 31 - Integer.numberOfLeadingZeros(rate)
    val mant = rate.toLong() shl (63 - exp)
    val e = 16383 + exp
    val b = ByteArray(10)
    b[0] = (e shr 8).toByte()
    b[1] = (e and 0xFF).toByte()
    for (i in 0 until 8) b[2 + i] = (mant ushr (56 - 8 * i)).toByte()
    return b
}

/** Converts a 16-bit little-endian WAV (as written by decodeToWav) into a 16-bit AIFF file. */
fun wavToAiff(wav: File, out: File, onProgress: (Float) -> Unit, isCancelled: () -> Boolean): Boolean {
    try {
        RandomAccessFile(wav, "r").use { r ->
            val hdr = ByteArray(44)
            r.readFully(hdr)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val ch = bb.getShort(22).toInt()
            val rate = bb.getInt(24)
            if (ch <= 0 || rate <= 0) return false
            val frameBytes = ch * 2
            val frames = (r.length() - 44) / frameBytes
            val dataBytes = frames * frameBytes
            DataOutputStream(out.outputStream().buffered()).use { os ->
                os.writeBytes("FORM")
                os.writeInt((46 + dataBytes).toInt())
                os.writeBytes("AIFF")
                os.writeBytes("COMM")
                os.writeInt(18)
                os.writeShort(ch)
                os.writeInt(frames.toInt())
                os.writeShort(16)
                os.write(ieee80(rate))
                os.writeBytes("SSND")
                os.writeInt((dataBytes + 8).toInt())
                os.writeInt(0)
                os.writeInt(0)
                val chunk = ByteArray(64 * 1024 - (64 * 1024 % frameBytes))
                var left = dataBytes
                while (left > 0) {
                    if (isCancelled()) return false
                    val n = minOf(chunk.size.toLong(), left).toInt()
                    r.readFully(chunk, 0, n)
                    var i = 0
                    while (i + 1 < n) {
                        val t = chunk[i]
                        chunk[i] = chunk[i + 1]
                        chunk[i + 1] = t
                        i += 2
                    }
                    os.write(chunk, 0, n)
                    left -= n
                    onProgress(1f - left.toFloat() / dataBytes)
                }
            }
        }
        return true
    } catch (e: Exception) {
        return false
    }
}
