@file:OptIn(UnstableApi::class)

package com.videotool

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.ImageView
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())

    private var uri: Uri? = null
    private var src: SrcInfo? = null
    private var startMs = 0L
    private var endMs = 0L
    private var outType = 0          // 0 = video MP4, 1 = audio M4A, 2 = audio WAV
    private var cropIdx = 0
    private var planMode = 0         // 0 = smart, 1 = target size, 2 = manual
    private var targetMb = 25f
    private var manualRes = 0
    private var manualBr = 1
    private var enhance = 0          // 0 off, 1 light, 2 strong
    private var audioClean = false
    private var fast = false
    private var hevc = false
    private var audioKbps = 128
    private var busy = false
    @Volatile private var cancelled = false
    private var transformer: Transformer? = null
    private var tempOut: File? = null

    private val weak by lazy { isWeakDevice(this) }
    private val hevcOk by lazy { hasEncoder("video/hevc") }

    private lateinit var videoView: VideoView
    private lateinit var infoText: TextView
    private lateinit var nameInput: EditText
    private lateinit var summaryText: TextView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var startBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var mediaBox: LinearLayout
    private lateinit var gVideo: LinearLayout
    private lateinit var gNormal: LinearLayout
    private lateinit var gTarget: LinearLayout
    private lateinit var gManual: LinearLayout
    private lateinit var gM4a: LinearLayout
    private lateinit var cleanBox: CheckBox
    private lateinit var typeChips: Chips
    private lateinit var startCtl: TimeCtl
    private lateinit var endCtl: TimeCtl

    // ------------------------------------------------------------------ UI helpers
    private val bg = Color.rgb(10, 16, 31)
    private val panel = Color.rgb(20, 30, 51)
    private val panelSoft = Color.rgb(27, 40, 66)
    private val accent = Color.rgb(48, 137, 255)
    private val ink = Color.rgb(238, 244, 255)
    private val muted = Color.rgb(160, 177, 204)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun gradient() = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(18, 91, 190), Color.rgb(66, 77, 220))).apply {
        cornerRadius = dp(18).toFloat()
    }

    private fun vbox() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun tv(t: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(if (size <= 13f) muted else ink)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(10), 0, dp(5))
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        textSize = 15f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = gradient()
        minHeight = dp(52)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        elevation = dp(2).toFloat()
        setOnClickListener { onClick() }
    }

    private fun addGap(parent: LinearLayout, height: Int = 10) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun status(m: String) { statusText.text = m }

    private inner class Chips(labels: List<String>, initial: Int, onSel: (Int) -> Unit) {
        private val ids = labels.map { View.generateViewId() }
        val rg = RadioGroup(this@MainActivity).apply { orientation = RadioGroup.HORIZONTAL }
        val view = HorizontalScrollView(this@MainActivity)

        init {
            labels.forEachIndexed { i, l ->
                rg.addView(RadioButton(this@MainActivity).apply {
                    id = ids[i]
                    text = l
                    textSize = 13f
                    setTextColor(ink)
                    buttonTintList = ColorStateList.valueOf(accent)
                    setPadding(dp(7), dp(6), dp(10), dp(6))
                })
            }
            rg.check(ids[initial])
            rg.setOnCheckedChangeListener { _, id -> onSel(ids.indexOf(id)) }
            view.addView(rg)
        }

        fun select(i: Int) = rg.check(ids[i])
    }

    private inner class TimeCtl(val title: String, val isStart: Boolean) {
        val root = vbox()
        val label = TextView(this@MainActivity).apply {
            setTextColor(ink)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }
        val seek = SeekBar(this@MainActivity).apply {
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
        }

        init {
            root.addView(label)
            root.addView(seek)
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            fun small(t: String, d: Long?) = Button(this@MainActivity).apply {
                text = t
                textSize = 11f
                isAllCaps = false
                setTextColor(ink)
                background = rounded(panelSoft, 10)
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(4), 0, dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    if (d == null) set(videoView.currentPosition.toLong()) else set(get() + d)
                }
            }
            row.addView(small("-1s", -1000L))
            row.addView(small("-0.1", -100L))
            row.addView(small("من المعاينة", null))
            row.addView(small("+0.1", 100L))
            row.addView(small("+1s", 1000L))
            root.addView(row)
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !busy) set(p * 100L)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        fun get() = if (isStart) startMs else endMs

        fun set(v: Long) {
            val dur = src?.durMs ?: return
            if (isStart) startMs = v.coerceIn(0L, endMs - 300L) else endMs = v.coerceIn(startMs + 300L, dur)
            startCtl.refresh()
            endCtl.refresh()
            videoView.seekTo(get().toInt())
            updateSummary()
        }

        fun refresh() {
            label.text = "$title: ${fmtTimeP(get())}"
            seek.max = ((src?.durMs ?: 0L) / 100).toInt()
            seek.progress = (get() / 100).toInt()
        }
    }

    // ------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = 0
        }

        val root = vbox().apply {
            setPadding(dp(18), dp(20), dp(18), dp(28))
            setBackgroundColor(bg)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            clipToPadding = false
            addView(root)
        }
        setContentView(scroll)

        // Branded header
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradient()
            setPadding(dp(16), dp(18), dp(16), dp(18))
        }
        val logo = ImageView(this).apply {
            setImageResource(com.videotool.R.mipmap.ic_launcher)
            contentDescription = "VideoTool app icon"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        hero.addView(logo, LinearLayout.LayoutParams(dp(66), dp(66)))
        val brandText = vbox().apply { setPadding(dp(13), 0, 0, 0) }
        brandText.addView(TextView(this).apply {
            text = "VideoTool"
            textSize = 25f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        brandText.addView(TextView(this).apply {
            text = "قص • ضغط • تحويل • تحسين"
            textSize = 13f
            setTextColor(Color.rgb(220, 234, 255))
        })
        hero.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(hero)
        addGap(root, 14)
        root.addView(tv("أدوات الفيديو والصوت", 18f, true))
        root.addView(tv("اختر ملفاً وخصص النتيجة قبل بدء المعالجة.", 13f))
        addGap(root, 8)
        root.addView(btn("＋   اختر فيديو أو ملف صوت") { pick() })

        mediaBox = vbox().apply {
            visibility = View.GONE
            background = rounded(panel, 22)
            setPadding(dp(15), dp(10), dp(15), dp(18))
        }
        val mediaParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mediaParams.topMargin = dp(16)
        root.addView(mediaBox, mediaParams)

        videoView = VideoView(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        mediaBox.addView(videoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210)))
        addGap(mediaBox, 4)
        mediaBox.addView(btn("▶   تشغيل / إيقاف المعاينة") {
            if (!busy) { if (videoView.isPlaying) videoView.pause() else videoView.start() }
        })
        infoText = tv("", 13f)
        infoText.background = rounded(panelSoft, 14)
        infoText.setPadding(dp(12), dp(11), dp(12), dp(11))
        mediaBox.addView(infoText)

        mediaBox.addView(tv("اسم الملف الناتج", 15f, true))
        nameInput = EditText(this).apply {
            hint = "مثال: video_edited"
            setHintTextColor(muted)
            setTextColor(ink)
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(panelSoft, 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
        }
        mediaBox.addView(nameInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))

        mediaBox.addView(tv("صيغة التصدير", 15f, true))
        typeChips = Chips(listOf("فيديو MP4", "صوت M4A", "صوت WAV"), 0) { outType = it; refreshUi() }
        mediaBox.addView(typeChips.view)

        mediaBox.addView(tv("تحديد المقطع", 15f, true))
        startCtl = TimeCtl("البداية", true)
        endCtl = TimeCtl("النهاية", false)
        mediaBox.addView(startCtl.root)
        mediaBox.addView(endCtl.root)

        // ---- video options
        gVideo = vbox()
        mediaBox.addView(gVideo)
        gVideo.addView(CheckBox(this).apply {
            text = "قص سريع بدون إعادة ترميز (يحافظ على الجودة)"
            setTextColor(ink)
            buttonTintList = ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, c -> fast = c; refreshUi() }
        })

        gNormal = vbox()
        gVideo.addView(gNormal)
        gNormal.addView(tv("نسبة الأبعاد", 15f, true))
        gNormal.addView(Chips(cropOpts.map { it.label }, 0) { cropIdx = it; updateSummary() }.view)

        gNormal.addView(tv("طريقة الضغط", 15f, true))
        gNormal.addView(Chips(listOf("ذكي تلقائي", "حجم مستهدف", "يدوي"), 0) { planMode = it; refreshUi() }.view)

        gTarget = vbox()
        gTarget.addView(EditText(this).apply {
            hint = "الحجم المطلوب بالميجابايت"
            setHintTextColor(muted)
            setTextColor(ink)
            background = rounded(panelSoft, 12)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText("25")
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    targetMb = s?.toString()?.toFloatOrNull()?.coerceAtLeast(0.3f) ?: 25f
                    updateSummary()
                }
            })
        })
        gNormal.addView(gTarget)

        gManual = vbox()
        gManual.addView(tv("الدقة", 14f, true))
        gManual.addView(Chips(manualResLabels, 0) { manualRes = it; updateSummary() }.view)
        gManual.addView(tv("معدل البت", 14f, true))
        gManual.addView(Chips(manualBrLabels, 1) { manualBr = it; updateSummary() }.view)
        gNormal.addView(gManual)

        if (hevcOk) {
            gNormal.addView(tv("ترميز الفيديو", 15f, true))
            gNormal.addView(Chips(listOf("H.264 متوافق", "H.265 أصغر"), 0) {
                hevc = it == 1
                updateSummary()
            }.view)
        }

        gNormal.addView(tv("تحسين الصورة", 15f, true))
        gNormal.addView(Chips(listOf("بدون", "خفيف", "قوي"), 0) { enhance = it; updateSummary() }.view)

        // ---- audio options
        gM4a = vbox()
        gM4a.addView(tv("جودة الصوت AAC", 15f, true))
        gM4a.addView(Chips(listOf("64 kbps", "128 kbps", "192 kbps", "256 kbps"), 1) {
            audioKbps = listOf(64, 128, 192, 256)[it]
            updateSummary()
        }.view)
        mediaBox.addView(gM4a)

        cleanBox = CheckBox(this).apply {
            text = "تنظيف الصوت (تقليل الهمهمة والضوضاء الخفيفة)"
            setTextColor(ink)
            buttonTintList = ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, c -> audioClean = c }
        }
        mediaBox.addView(cleanBox)

        summaryText = tv("", 13f)
        summaryText.background = rounded(panelSoft, 14)
        summaryText.setPadding(dp(12), dp(12), dp(12), dp(12))
        mediaBox.addView(summaryText)

        startBtn = btn("ابدأ المعالجة") { startExport() }
        val startParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        startParams.topMargin = dp(14)
        mediaBox.addView(startBtn, startParams)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(accent)
            visibility = View.GONE
        }
        mediaBox.addView(progress)
        cancelBtn = btn("إلغاء المعالجة") { cancelExport() }.apply {
            visibility = View.GONE
            background = rounded(Color.rgb(155, 55, 70), 14)
        }
        mediaBox.addView(cancelBtn)
        statusText = tv("", 14f, true)
        mediaBox.addView(statusText)
        mediaBox.addView(tv("تبقى الملفات محفوظة في مجلد VideoTool داخل Movies أو Music.", 12f))
    }

    override fun onDestroy() {
        super.onDestroy()
        transformer?.cancel()
        tempOut?.delete()
        if (::videoView.isInitialized) videoView.stopPlayback()
    }

    // ------------------------------------------------------------------ picking
    private fun pick() {
        if (busy) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
        }
        startActivityForResult(i, 1)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { load(it) }
    }

    private fun displayName(u: Uri): String {
        var name = "VideoTool_export"
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) { }
        return name
    }

    private fun load(u: Uri) {
        val s = probe(this, u)
        if (s == null || s.durMs < 1000) {
            toast("تعذر قراءة الملف أو أنه قصير جداً")
            return
        }
        uri = u
        src = s
        val originalName = displayName(u)
        nameInput.setText(originalName.substringBeforeLast('.', originalName).take(48))
        startMs = 0L
        endMs = s.durMs
        mediaBox.visibility = View.VISIBLE
        videoView.setVideoURI(u)
        videoView.setOnPreparedListener { videoView.seekTo(1) }
        val sb = StringBuilder()
        if (s.hasVideo) sb.append("${s.w}x${s.h} • ")
        sb.append("${fmtTime(s.durMs)} • ${fmtSize(s.sizeBytes)}")
        if (s.bitrate > 0) sb.append(" • ${s.bitrate / 1000} kbps")
        if (weak) sb.append("\nجهازك محدود الموارد: الخطة الذكية تحدد الدقة بحد أقصى 720p والتحسين قد يكون بطيئاً.")
        if (!s.hasVideo) sb.append("\nملف صوتي: خيارات الفيديو معطلة.")
        infoText.text = sb.toString()
        status("")
        typeChips.select(if (s.hasVideo) 0 else 1)
        startCtl.refresh()
        endCtl.refresh()
        refreshUi()
    }

    // ------------------------------------------------------------------ plan / summary
    private fun outSize(s: SrcInfo): Pair<Int, Int> {
        val a = cropOpts[cropIdx].ratio ?: return s.w to s.h
        val sr = s.w.toFloat() / s.h
        return if (sr > a) ((s.h * a).toInt() and 1.inv()) to s.h else s.w to ((s.w / a).toInt() and 1.inv())
    }

    private fun currentPlan(): Plan {
        val s = src!!
        val (ow, oh) = outSize(s)
        val durS = (endMs - startMs) / 1000f
        return when (planMode) {
            0 -> smartPlan(s, ow, oh, durS, hevc, weak, null)
            1 -> smartPlan(s, ow, oh, durS, hevc, weak, targetMb)
            else -> {
                val sh = manualResShort[manualRes]
                val th = if (sh == 0 || sh >= minOf(ow, oh)) 0 else heightFor(sh, ow, oh)
                Plan(th, manualBrValues[manualBr], "")
            }
        }
    }

    private fun refreshUi() {
        if (src == null) return
        gVideo.visibility = if (outType == 0) View.VISIBLE else View.GONE
        gNormal.visibility = if (fast) View.GONE else View.VISIBLE
        gTarget.visibility = if (planMode == 1) View.VISIBLE else View.GONE
        gManual.visibility = if (planMode == 2) View.VISIBLE else View.GONE
        gM4a.visibility = if (outType == 1) View.VISIBLE else View.GONE
        cleanBox.visibility = if (outType == 2 || (outType == 0 && fast)) View.GONE else View.VISIBLE
        updateSummary()
    }

    private fun updateSummary() {
        val s = src ?: return
        val durMs = endMs - startMs
        val durS = durMs / 1000f
        val sb = StringBuilder("المدة بعد القص: ${fmtTimeP(durMs)}\n")
        when (outType) {
            0 -> if (fast) {
                sb.append("قص سريع: بدون إعادة ترميز، يبدأ من أقرب إطار رئيسي. إذا لم يدعمه الملف ننتقل تلقائياً للمعالجة العادية.")
            } else {
                val p = currentPlan()
                val (ow, oh) = outSize(s)
                val fw = if (p.th > 0) ((ow.toLong() * p.th / oh).toInt() and 1.inv()) else ow
                val fh = if (p.th > 0) p.th else oh
                val est = ((p.vb + 96_000L) * durS / 8f).toLong()
                sb.append("الناتج: ${fw}x$fh • ${p.vb / 1000} kbps • ${if (hevc) "H.265" else "H.264"} • ≈ ${fmtSize(est)}")
                if (p.note.isNotEmpty()) sb.append("\n${p.note}")
                if (s.bitrate in 1..1_200_000 && planMode == 0) sb.append("\nالفيديو مضغوط أصلاً، لن يتغير حجمه كثيراً.")
                if (cropIdx == 0 && enhance == 0 && (startMs > 0 || endMs < s.durMs)) {
                    sb.append("\nنصيحة: للقص فقط فعّل \"القص السريع\" لتوفير الوقت والجودة.")
                }
            }
            1 -> sb.append("الناتج: M4A (AAC) ${audioKbps} kbps ≈ ${fmtSize((audioKbps * 125L * durMs / 1000))}")
            else -> sb.append("الناتج: WAV غير مضغوط ≈ ${fmtSize(176_400L * durMs / 1000)} (ستيريو 44.1k)")
        }
        summaryText.text = sb.toString()
    }

    // ------------------------------------------------------------------ export
    private fun startExport() {
        val s = src ?: return
        if (busy) return
        if (Build.VERSION.SDK_INT in 23..28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 7)
            toast("اسمح بالتخزين ثم اضغط ابدأ مرة ثانية")
            return
        }
        if (outType == 0 && !s.hasVideo) { toast("هذا الملف صوتي فقط"); return }
        cancelled = false
        when (outType) {
            0 -> exportVideo(fast)
            1 -> exportM4a()
            else -> exportWav()
        }
    }

    private fun clip(useFast: Boolean): MediaItem.ClippingConfiguration {
        val b = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
        if (useFast) b.setStartsAtKeyFrame(true)
        return b.build()
    }

    private fun exportVideo(useFast: Boolean) {
        val s = src ?: return
        val u = uri ?: return
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip(useFast)).build()
        val vEffects = mutableListOf<Effect>()
        val aProcs = mutableListOf<AudioProcessor>()
        val tb = Transformer.Builder(this)

        if (!useFast) {
            val a = cropOpts[cropIdx].ratio
            if (a != null) {
                val sr = s.w.toFloat() / s.h
                if (sr > a) {
                    val f = a / sr
                    vEffects.add(Crop(-f, f, -1f, 1f))
                } else {
                    val f = sr / a
                    vEffects.add(Crop(-1f, 1f, -f, f))
                }
            }
            val plan = currentPlan()
            if (plan.th > 0) vEffects.add(Presentation.createForHeight(plan.th))
            if (enhance > 0) vEffects.add(EnhanceEffect(enhance))
            if (audioClean) aProcs.add(AudioCleanProcessor())
            tb.setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            tb.setEncoderFactory(
                DefaultEncoderFactory.Builder(this)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(plan.vb).build())
                    .setEnableFallback(true)
                    .build()
            )
        }
        val edited = EditedMediaItem.Builder(item).setEffects(Effects(aProcs, vEffects)).build()
        runTransformer(tb, edited, "mp4", "video/mp4", true, if (useFast) ({ exportVideo(false) }) else null)
    }

    private fun exportM4a() {
        val u = uri ?: return
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip(false)).build()
        val aProcs = mutableListOf<AudioProcessor>()
        if (audioClean) aProcs.add(AudioCleanProcessor())
        val edited = EditedMediaItem.Builder(item)
            .setRemoveVideo(true)
            .setEffects(Effects(aProcs, emptyList<Effect>()))
            .build()
        val tb = Transformer.Builder(this)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(this)
                    .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(audioKbps * 1000).build())
                    .build()
            )
        runTransformer(tb, edited, "m4a", "audio/mp4", false, null)
    }

    private fun exportWav() {
        val u = uri ?: return
        val s = startMs * 1000L
        val e = endMs * 1000L
        setBusy(true)
        status("جاري التحويل إلى WAV...")
        Thread {
            val out = File(cacheDir, "vt_${System.nanoTime()}.wav")
            tempOut = out
            val ok = decodeToWav(this, u, s, e, out, { p -> ui.post { progress.progress = (p * 100).toInt() } }, { cancelled })
            if (cancelled) { out.delete(); return@Thread }
            if (!ok) {
                out.delete()
                ui.post { fail("فشل التحويل: الصيغة غير مدعومة على هذا الجهاز") }
                return@Thread
            }
            finishOk(out, "wav", "audio/x-wav", false)
        }.start()
    }

    private fun runTransformer(
        tb: Transformer.Builder,
        edited: EditedMediaItem,
        ext: String,
        mime: String,
        isVideo: Boolean,
        fallback: (() -> Unit)?,
    ) {
        val out = File(cacheDir, "vt_${System.nanoTime()}.$ext")
        tempOut = out
        val t = tb.addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                finishOk(out, ext, mime, isVideo)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                out.delete()
                if (cancelled) return
                if (fallback != null) {
                    status("القص السريع غير مدعوم لهذا الملف، جاري المعالجة العادية...")
                    ui.post { fallback() }
                } else {
                    fail("فشل: ${exportException.errorCodeName}\n${exportException.message}")
                }
            }
        }).build()
        transformer = t
        setBusy(true)
        status("جاري المعالجة...")
        try {
            t.start(edited, out.absolutePath)
        } catch (e: Exception) {
            fail("تعذر البدء: ${e.message}")
            return
        }
        val holder = ProgressHolder()
        ui.post(object : Runnable {
            override fun run() {
                if (!busy || transformer !== t) return
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    progress.progress = holder.progress
                }
                ui.postDelayed(this, 400)
            }
        })
    }

    private fun finishOk(out: File, ext: String, mime: String, isVideo: Boolean) {
        ui.post { status("جاري الحفظ في المعرض...") }
        val customName = nameInput.text?.toString()
        Thread {
            val ok = try { saveOutput(this, out, mime, isVideo, ext, customName) } catch (e: Exception) { false }
            val size = out.length()
            out.delete()
            val orig = src?.sizeBytes ?: 0L
            ui.post {
                transformer = null
                setBusy(false)
                val folder = if (isVideo) "Movies/VideoTool" else "Music/VideoTool"
                status(
                    if (ok) "تم الحفظ ✓ ($folder)\nالأصلي ${fmtSize(orig)} ← الناتج ${fmtSize(size)}"
                    else "فشل الحفظ في المعرض"
                )
            }
        }.start()
    }

    private fun fail(m: String) {
        transformer = null
        setBusy(false)
        status(m)
    }

    private fun cancelExport() {
        if (!busy) return
        cancelled = true
        transformer?.cancel()
        transformer = null
        tempOut?.delete()
        setBusy(false)
        status("تم الإلغاء")
    }

    private fun setBusy(b: Boolean) {
        busy = b
        startBtn.isEnabled = !b
        cancelBtn.visibility = if (b) View.VISIBLE else View.GONE
        progress.visibility = if (b) View.VISIBLE else View.GONE
        progress.progress = 0
        if (b) {
            videoView.pause()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
