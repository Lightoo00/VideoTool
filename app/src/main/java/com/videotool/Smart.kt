package com.videotool

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class SrcInfo(
    val w: Int,
    val h: Int,
    val durMs: Long,
    val bitrate: Long,
    val fps: Float,
    val hasVideo: Boolean,
    val sizeBytes: Long,
)

data class Plan(val th: Int, val vb: Int, val note: String)

data class CropOpt(val label: String, val ratio: Float?)

val cropOpts get() = listOf(
    CropOpt(tr("بدون"), null),
    CropOpt("1:1", 1f),
    CropOpt("16:9", 16f / 9f),
    CropOpt("9:16", 9f / 16f),
    CropOpt("4:3", 4f / 3f),
    CropOpt("3:4", 3f / 4f),
    CropOpt("21:9", 21f / 9f),
)

val manualResLabels get() = listOf(tr("أصلي"), "1080p", "720p", "480p", "360p", "240p")
val manualResShort = listOf(0, 1080, 720, 480, 360, 240)
val manualBrLabels = listOf("6 Mbps", "3 Mbps", "1.5 Mbps", "800 kbps", "400 kbps")
val manualBrValues = listOf(6_000_000, 3_000_000, 1_500_000, 800_000, 400_000)

fun fmt(f: String, vararg a: Any): String = String.format(Locale.US, f, *a)

fun fmtSize(bytes: Long): String = fmt("%.1f MB", bytes / 1048576.0)

fun fmtTime(ms: Long): String {
    val s = ms / 1000
    return fmt("%d:%02d", s / 60, s % 60)
}

fun fmtTimeP(ms: Long): String {
    val t = ms / 100
    val s = t / 10
    return fmt("%d:%02d.%d", s / 60, s % 60, t % 10)
}

fun sizeOf(ctx: Context, uri: Uri): Long = try {
    ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
} catch (e: Exception) {
    0L
}

fun probe(ctx: Context, uri: Uri): SrcInfo? {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(ctx, uri)
        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        val hasVideo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes" && w > 0 && h > 0
        val size = sizeOf(ctx, uri)
        var br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
        if (br <= 0 && dur > 0) br = size * 8000L / dur
        var fps = 30f
        if (Build.VERSION.SDK_INT >= 23) {
            val f = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
            if (f != null && f in 5f..120f) fps = f
        }
        return SrcInfo(w, h, dur, br, fps, hasVideo, size)
    } catch (e: Exception) {
        return null
    } finally {
        try { r.release() } catch (e: Exception) { }
    }
}

fun hasEncoder(mime: String): Boolean = try {
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
        ci.isEncoder && ci.supportedTypes.any { it.equals(mime, ignoreCase = true) }
    }
} catch (e: Exception) {
    false
}

fun isWeakDevice(ctx: Context): Boolean {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    return am.isLowRamDevice || am.memoryClass <= 128 || Runtime.getRuntime().availableProcessors() <= 4
}

fun heightFor(shortSide: Int, ow: Int, oh: Int): Int {
    val th = if (ow >= oh) shortSide else (shortSide.toLong() * oh / ow).toInt()
    return th and 1.inv()
}

/** Smart plan: picks resolution + bitrate so quality stays reasonable for the bitrate budget. */
fun smartPlan(s: SrcInfo, ow: Int, oh: Int, durS: Float, hevc: Boolean, weak: Boolean, targetMb: Float?): Plan {
    val audioBps = 96_000L
    val shortSrc = min(ow, oh)
    val cap = if (weak) 720 else 1080
    var note = ""
    var vb: Long
    if (targetMb != null) {
        vb = (targetMb * 8_388_608f / max(durS, 1f)).toLong() - audioBps
        val srcV = max(s.bitrate - audioBps, 300_000L)
        if (vb > srcV) {
            vb = srcV
            note = tr("الحجم المطلوب أكبر من الأصلي، تم تقليله تلقائياً")
        }
    } else {
        vb = (max(s.bitrate - audioBps, 300_000L) * (if (hevc) 0.35 else 0.5)).toLong()
    }
    vb = vb.coerceIn(120_000L, 14_000_000L)

    val top = min(shortSrc, cap)
    val ladder = listOf(top) + listOf(1080, 720, 540, 480, 360, 240).filter { it < top }
    var chosen = ladder.last()
    for (sh in ladder) {
        val w = if (ow >= oh) sh * ow.toFloat() / oh else sh.toFloat()
        val h = if (ow >= oh) sh.toFloat() else sh * oh.toFloat() / ow
        if (vb / (w * h * s.fps) >= 0.045f) { chosen = sh; break }
    }
    val th = if (chosen >= shortSrc) 0 else heightFor(chosen, ow, oh)
    return Plan(th, vb.toInt(), note)
}

fun saveOutput(
    ctx: Context,
    file: File,
    mime: String,
    kind: Int, // 0 = video, 1 = audio, 2 = image
    ext: String,
    customName: String? = null,
): Boolean {
    val safeBase = customName.orEmpty()
        .substringBeforeLast('.', customName.orEmpty())
        .replace(Regex("[^\\p{L}\\p{N}_ -]"), "_")
        .trim()
        .replace(Regex("\\s+"), "_")
        .take(48)
        .ifBlank { "VideoTool_${System.currentTimeMillis()}" }
    val name = "$safeBase.$ext"
    val dirType = when (kind) { 0 -> Environment.DIRECTORY_MOVIES; 1 -> Environment.DIRECTORY_MUSIC; else -> Environment.DIRECTORY_PICTURES }
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dirType/VideoTool")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = when (kind) { 0 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI; 1 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI; else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI }
        val resolver = ctx.contentResolver
        val out = resolver.insert(coll, values) ?: return false
        resolver.openOutputStream(out)?.use { os -> file.inputStream().use { it.copyTo(os) } } ?: return false
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(out, values, null, null)
        return true
    }
    @Suppress("DEPRECATION")
    val dir = File(Environment.getExternalStoragePublicDirectory(dirType), "VideoTool")
    dir.mkdirs()
    val dst = File(dir, name)
    file.copyTo(dst, overwrite = true)
    MediaScannerConnection.scanFile(ctx, arrayOf(dst.path), arrayOf(mime), null)
    return true
}
