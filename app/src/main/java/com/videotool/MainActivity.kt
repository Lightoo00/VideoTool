@file:OptIn(UnstableApi::class)

package com.videotool

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.ImageView
import android.widget.FrameLayout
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.FileOutputStream
import android.provider.Settings
import android.os.Build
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

    private lateinit var videoView: PlayerView
    private var player: ExoPlayer? = null
    private lateinit var homePanel: LinearLayout
    private lateinit var editorHeader: LinearLayout
    private lateinit var pickButton: Button
    private var activeTool = "trim"
    private var pendingInstallUri: Uri? = null
    private var requiredUpdateUrl: String? = null
    private var updatePromptShowing = false
    private var startupOverlay: View? = null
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
    private lateinit var fastBox: CheckBox
    private lateinit var typeChips: Chips
    private lateinit var startCtl: TimeCtl
    private lateinit var endCtl: TimeCtl

    // ------------------------------------------------------------------ UI helpers + persistent appearance settings
    private val prefs by lazy { getSharedPreferences("videotool_preferences", Context.MODE_PRIVATE) }
    private val themeMode: String get() = prefs.getString("theme_mode", "midnight") ?: "midnight"
    private val accentName: String get() = prefs.getString("accent_color", "blue") ?: "blue"
    private val compactUi: Boolean get() = prefs.getBoolean("compact_ui", false)

    private val bg: Int get() = when (themeMode) {
        "oled" -> Color.rgb(0, 0, 0)
        "light" -> Color.rgb(245, 247, 252)
        else -> Color.rgb(10, 16, 31)
    }
    private val panel: Int get() = when (themeMode) {
        "oled" -> Color.rgb(14, 14, 17)
        "light" -> Color.rgb(255, 255, 255)
        else -> Color.rgb(20, 30, 51)
    }
    private val panelSoft: Int get() = when (themeMode) {
        "oled" -> Color.rgb(27, 27, 32)
        "light" -> Color.rgb(232, 237, 246)
        else -> Color.rgb(27, 40, 66)
    }
    private val accent: Int get() = when (accentName) {
        "violet" -> Color.rgb(151, 104, 255)
        "teal" -> Color.rgb(0, 180, 160)
        "amber" -> Color.rgb(239, 164, 52)
        "rose" -> Color.rgb(235, 91, 133)
        else -> Color.rgb(48, 137, 255)
    }
    private val ink: Int get() = if (themeMode == "light") Color.rgb(28, 38, 56) else Color.rgb(238, 244, 255)
    private val muted: Int get() = if (themeMode == "light") Color.rgb(93, 106, 128) else Color.rgb(160, 177, 204)

    private fun dp(v: Int) = (v * resources.displayMetrics.density * if (compactUi) 0.92f else 1f).toInt()

    private fun rounded(color: Int, radius: Int = 18) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun gradient(): GradientDrawable {
        val c = accent
        val darker = Color.rgb((Color.red(c) * 0.68f).toInt(), (Color.green(c) * 0.68f).toInt(), (Color.blue(c) * 0.78f).toInt())
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(darker, c)).apply {
            cornerRadius = dp(18).toFloat()
        }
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
                    if (d == null) set(player?.currentPosition ?: 0L) else set(get() + d)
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
            player?.seekTo(get())
            updateSummary()
        }

        fun refresh() {
            label.text = "$title: ${fmtTimeP(get())}"
            seek.max = ((src?.durMs ?: 0L) / 100).toInt()
            seek.progress = (get() / 100).toInt()
        }
    }

    // ------------------------------------------------------------------ settings / personalization
    private fun showSettings() {
        val content = vbox().apply {
            setPadding(dp(18), dp(8), dp(18), dp(8))
            setBackgroundColor(bg)
        }
        content.addView(tv("خصّص VideoTool بالطريقة التي تناسبك", 18f, true))
        content.addView(tv("تُحفظ اختياراتك تلقائياً وتبقى بعد إغلاق التطبيق.", 12f))

        fun section(title: String, hint: String): LinearLayout {
            val card = vbox().apply {
                background = rounded(panel, 16)
                setPadding(dp(13), dp(8), dp(13), dp(12))
            }
            card.addView(tv(title, 15f, true))
            card.addView(tv(hint, 11f))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(10)
            content.addView(card, lp)
            return card
        }

        fun options(card: LinearLayout, labels: List<String>, selected: Int): RadioGroup {
            val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
            val ids = labels.indices.map { View.generateViewId() }
            labels.forEachIndexed { index, label ->
                group.addView(RadioButton(this).apply {
                    id = ids[index]
                    text = label
                    textSize = 13f
                    setTextColor(ink)
                    buttonTintList = ColorStateList.valueOf(accent)
                    setPadding(dp(4), dp(3), dp(4), dp(3))
                })
            }
            group.check(ids[selected.coerceIn(labels.indices)])
            card.addView(group)
            return group
        }

        val themeCard = section("المظهر العام", "اختر طابع التطبيق، ويمكنك تغييره في أي وقت.")
        val themes = listOf("ليلي أنيق — التدرج الأزرق الافتراضي", "أسود OLED — أسود حقيقي لتوفير طاقة شاشات OLED", "فاتح — واجهة هادئة وواضحة نهاراً")
        val themeGroup = options(themeCard, themes, when (themeMode) { "oled" -> 1; "light" -> 2; else -> 0 })

        val colorCard = section("اللون الرئيسي", "يتغير به لون الأزرار ومؤشرات التحكم والتفاصيل.")
        val colors = listOf("أزرق كهربائي", "بنفسجي", "تركوازي", "ذهبي", "وردي")
        val colorGroup = options(colorCard, colors, listOf("blue", "violet", "teal", "amber", "rose").indexOf(accentName).coerceAtLeast(0))

        val densityCard = section("كثافة الواجهة", "اختر المسافات التي تجعل الاستخدام مريحاً على شاشة جهازك.")
        val densityGroup = options(densityCard, listOf("مريحة — مساحات أوسع ولمس أسهل", "مضغوطة — محتوى أكثر في مساحة أقل"), if (compactUi) 1 else 0)

        val preview = section("معاينة اختياراتك", "سيُعاد تطبيق المظهر فور الضغط على تطبيق.")
        val sample = TextView(this).apply {
            text = "VideoTool   •   قص  •  ضغط  •  تحويل"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = gradient()
            setPadding(dp(12), dp(14), dp(12), dp(14))
        }
        preview.addView(sample)
        fun selectedIndex(group: RadioGroup): Int = group.indexOfChild(group.findViewById(group.checkedRadioButtonId)).coerceAtLeast(0)
        fun refreshPreview() {
            val chosenAccent = when (selectedIndex(colorGroup)) {
                1 -> Color.rgb(151, 104, 255)
                2 -> Color.rgb(0, 180, 160)
                3 -> Color.rgb(239, 164, 52)
                4 -> Color.rgb(235, 91, 133)
                else -> Color.rgb(48, 137, 255)
            }
            val darker = Color.rgb((Color.red(chosenAccent) * 0.68f).toInt(),
                (Color.green(chosenAccent) * 0.68f).toInt(), (Color.blue(chosenAccent) * 0.78f).toInt())
            sample.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(darker, chosenAccent)).apply {
                cornerRadius = dp(18).toFloat()
            }
            sample.text = if (selectedIndex(densityGroup) == 1)
                "VideoTool  •  واجهة مضغوطة  •  معاينة مباشرة" else "VideoTool   •   قص  •  ضغط  •  تحويل"
            sample.alpha = if (selectedIndex(themeGroup) == 1) 0.94f else 1f
        }
        themeGroup.setOnCheckedChangeListener { _, _ -> refreshPreview() }
        colorGroup.setOnCheckedChangeListener { _, _ -> refreshPreview() }
        densityGroup.setOnCheckedChangeListener { _, _ -> refreshPreview() }
        refreshPreview()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(content)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("⚙  الإعدادات والتخصيص")
            .setView(scroll)
            .setPositiveButton("تطبيق") { _, _ ->
                val themeIndex = selectedIndex(themeGroup)
                val colorIndex = selectedIndex(colorGroup)
                val densityIndex = selectedIndex(densityGroup)
                val theme = listOf("midnight", "oled", "light")[themeIndex.coerceIn(0, 2)]
                val color = listOf("blue", "violet", "teal", "amber", "rose")[colorIndex.coerceIn(0, 4)]
                prefs.edit().putString("theme_mode", theme).putString("accent_color", color)
                    .putBoolean("compact_ui", densityIndex == 1).apply()
                recreate()
            }
            .setNeutralButton("استعادة الافتراضي") { _, _ ->
                prefs.edit().clear().apply()
                recreate()
            }
            .setNegativeButton("إغلاق", null)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(rounded(panel, 20))
        dialog.findViewById<TextView>(android.R.id.alertTitle)?.setTextColor(ink)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(muted)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(muted)
    }

    // ------------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= 26) {
            window.decorView.systemUiVisibility = if (themeMode == "light")
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        } else if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = if (themeMode == "light") View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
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
        val settingsButton = TextView(this).apply {
            text = "⚙"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.argb(48, 255, 255, 255), 14)
            isClickable = true
            isFocusable = true
            contentDescription = "الإعدادات والتخصيص"
            setOnClickListener { showSettings() }
        }
        hero.addView(settingsButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(hero)
        addGap(root, 14)
        homePanel = vbox().apply {
            background = rounded(panel, 22)
            setPadding(dp(15), dp(14), dp(15), dp(16))
        }
        homePanel.addView(tv("مركز أدوات الفيديو", 21f, true))
        homePanel.addView(tv("اختر المهمة التي تريد تنفيذها، وستفتح لك صفحة مخصصة لها.", 13f))
        addGap(homePanel, 8)
        fun toolCard(icon: String, title: String, subtitle: String, color: Int, key: String) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(panelSoft, 16)
                setPadding(dp(14), dp(13), dp(14), dp(13))
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(key) }
            }
            val mark = TextView(this).apply {
                text = icon
                textSize = 25f
                gravity = Gravity.CENTER
                setTextColor(color)
                background = rounded(Color.argb(35, Color.red(color), Color.green(color), Color.blue(color)), 12)
            }
            card.addView(mark, LinearLayout.LayoutParams(dp(52), dp(52)))
            val labels = vbox().apply { setPadding(dp(12), 0, 0, 0) }
            labels.addView(TextView(this@MainActivity).apply { text = title; textSize = 16f; setTextColor(ink); setTypeface(typeface, Typeface.BOLD) })
            labels.addView(TextView(this@MainActivity).apply { text = subtitle; textSize = 12f; setTextColor(muted) })
            card.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(TextView(this).apply { text = "›"; textSize = 28f; setTextColor(muted) })
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(9)
            homePanel.addView(card, lp)
        }
        toolCard("✂", "قص الفيديو", "تحديد البداية والنهاية وقص المقطع", Color.rgb(255, 184, 77), "trim")
        toolCard("▣", "ضغط الفيديو", "تقليل الحجم والتحكم بالدقة والجودة", Color.rgb(63, 180, 255), "compress")
        toolCard("⇄", "تحويل الصيغ", "تحويل الفيديو أو استخراج الصوت", Color.rgb(91, 218, 164), "convert")
        toolCard("✦", "تحسين الفيديو", "تحسين الصورة وتنظيف الصوت", Color.rgb(185, 132, 255), "enhance")
        root.addView(homePanel)

        editorHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        editorHeader.addView(btn("‹   رجوع للأدوات") { showHome() })
        editorHeader.addView(tv("صفحة المهمة", 20f, true))
        root.addView(editorHeader)
        pickButton = btn("＋   اختر فيديو أو ملف صوت") { pick() }.apply { visibility = View.GONE }
        root.addView(pickButton)

        mediaBox = vbox().apply {
            visibility = View.GONE
            background = rounded(panel, 22)
            setPadding(dp(15), dp(10), dp(15), dp(18))
        }
        val mediaParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mediaParams.topMargin = dp(16)
        root.addView(mediaBox, mediaParams)

        videoView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            useController = true
            controllerAutoShow = true
        }
        mediaBox.addView(videoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)))
        addGap(mediaBox, 4)
        mediaBox.addView(tv("المعاينة", 14f, true))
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
        fastBox = CheckBox(this).apply {
            text = "قص سريع بدون إعادة ترميز (يحافظ على الجودة)"
            setTextColor(ink)
            buttonTintList = ColorStateList.valueOf(accent)
            setOnCheckedChangeListener { _, c -> fast = c; refreshUi() }
        }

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
        showLightooSplash()
        checkForUpdates()
    }

    override fun onResume() {
        super.onResume()
        pendingInstallUri?.let { uri ->
            if (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()) {
                pendingInstallUri = null
                launchInstaller(uri)
                return
            }
        }
        // If the user cancels Android's installer, keep the mandatory update gate active.
        requiredUpdateUrl?.let { if (!updatePromptShowing) showMandatoryUpdateDialog(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        transformer?.cancel()
        tempOut?.delete()
        if (::videoView.isInitialized) videoView.player = null
        player?.release()
        player = null
    }

    private fun openTool(key: String) {
        activeTool = key
        homePanel.visibility = View.GONE
        editorHeader.visibility = View.VISIBLE
        pickButton.visibility = View.VISIBLE
        mediaBox.visibility = View.GONE
        val heading = when (key) {
            "trim" -> "قص الفيديو"
            "compress" -> "ضغط الفيديو"
            "convert" -> "تحويل الصيغ واستخراج الصوت"
            else -> "تحسين الفيديو والصوت"
        }
        (editorHeader.getChildAt(1) as TextView).text = heading
        outType = if (key == "convert") 1 else 0
        fast = key == "trim"
        enhance = 0
        if (::fastBox.isInitialized) fastBox.isChecked = fast
        refreshUi()
    }

    private fun showHome() {
        if (busy) { toast("انتظر انتهاء المعالجة أولاً"); return }
        player?.pause()
        mediaBox.visibility = View.GONE
        editorHeader.visibility = View.GONE
        pickButton.visibility = View.GONE
        homePanel.visibility = View.VISIBLE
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
        if (s.hasVideo) {
            player?.release()
            player = ExoPlayer.Builder(this).build().also { exo ->
                videoView.player = exo
                exo.setMediaItem(MediaItem.fromUri(u))
                exo.prepare()
                exo.pause()
                exo.seekTo(0)
            }
        } else {
            player?.release(); player = null; videoView.player = null
        }
        val sb = StringBuilder()
        if (s.hasVideo) sb.append("${s.w}x${s.h} • ")
        sb.append("${fmtTime(s.durMs)} • ${fmtSize(s.sizeBytes)}")
        if (s.bitrate > 0) sb.append(" • ${s.bitrate / 1000} kbps")
        if (weak) sb.append("\nجهازك محدود الموارد: الخطة الذكية تحدد الدقة بحد أقصى 720p والتحسين قد يكون بطيئاً.")
        if (!s.hasVideo) sb.append("\nملف صوتي: خيارات الفيديو معطلة.")
        infoText.text = sb.toString()
        status("")
        typeChips.select(if (!s.hasVideo || activeTool == "convert") 1 else 0)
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
        val isTrim = activeTool == "trim"
        val isCompress = activeTool == "compress"
        val isConvert = activeTool == "convert"
        val isEnhance = activeTool == "enhance"

        // Each workspace exposes only the controls that belong to its task.
        typeChips.view.visibility = if (isConvert) View.VISIBLE else View.GONE
        startCtl.root.visibility = if (isTrim || isConvert) View.VISIBLE else View.GONE
        endCtl.root.visibility = if (isTrim || isConvert) View.VISIBLE else View.GONE
        gVideo.visibility = if ((isCompress || isEnhance) && outType == 0) View.VISIBLE else View.GONE
        fastBox.visibility = if (isTrim) View.VISIBLE else View.GONE
        gNormal.visibility = if (!fast && (isCompress || isEnhance)) View.VISIBLE else View.GONE
        // Compression controls: crop, bitrate/size and codec. Enhancement controls: image and audio only.
        for (i in 0 until gNormal.childCount) {
            val child = gNormal.getChildAt(i)
            val enhancementControl = child === gNormal.getChildAt(gNormal.childCount - 1) ||
                child === gNormal.getChildAt(gNormal.childCount - 2)
            child.visibility = when {
                isEnhance -> if (enhancementControl) View.VISIBLE else View.GONE
                isCompress -> if (enhancementControl) View.GONE else View.VISIBLE
                else -> View.GONE
            }
        }
        gTarget.visibility = if (isCompress && planMode == 1) View.VISIBLE else View.GONE
        gManual.visibility = if (isCompress && planMode == 2) View.VISIBLE else View.GONE
        gM4a.visibility = if (isConvert && outType == 1) View.VISIBLE else View.GONE
        cleanBox.visibility = if (isEnhance || (isConvert && outType == 1)) View.VISIBLE else View.GONE
        updateSummary()
    }

    private fun updateSummary() {
        val s = src ?: return
        val durMs = endMs - startMs
        val durS = durMs / 1000f
        val taskLabel = when (activeTool) {
            "trim" -> "قص الفيديو"
            "compress" -> "ضغط الفيديو"
            "convert" -> "تحويل الصيغة"
            else -> "تحسين الفيديو"
        }
        val sb = StringBuilder("المهمة: $taskLabel\nالمدة: ${fmtTimeP(durMs)}\n")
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
            player?.pause()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Lightoo branded startup screen. It stays visible while GitHub is checked.
    private fun showLightooSplash() {
        val content = findViewById<FrameLayout>(android.R.id.content)
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(8, 20, 48), Color.rgb(22, 82, 170), Color.rgb(52, 62, 176)))
        }
        overlay.addView(TextView(this).apply {
            text = "LIGHTOO"
            textSize = 38f
            letterSpacing = 0.16f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        overlay.addView(TextView(this).apply {
            text = "VIDEO TOOL"
            textSize = 17f
            letterSpacing = 0.22f
            setTextColor(Color.rgb(220, 235, 255))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(4))
        })
        overlay.addView(TextView(this).apply {
            text = "by Lightoo"
            textSize = 13f
            setTextColor(Color.rgb(205, 220, 255))
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(26))
        })
        overlay.addView(ProgressBar(this).apply { isIndeterminate = true })
        content.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        startupOverlay = overlay
    }

    private fun dismissLightooSplash() {
        (startupOverlay?.parent as? android.view.ViewGroup)?.removeView(startupOverlay)
        startupOverlay = null
    }

    // In-app updater. Android still requires user confirmation for package installation.
    private var updateDialog: AlertDialog? = null
    private var updateProgress: ProgressBar? = null
    private var updateStatus: TextView? = null
    private var updateInstallButton: Button? = null
    private var downloadedUpdateUri: Uri? = null
    private var updateDownloading = false

    private fun checkForUpdates() {
        Thread {
            try {
                val api = java.net.URL("https://api.github.com/repos/Lightoo00/VideoTool/releases/latest")
                val conn = api.openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 12000
                conn.readTimeout = 12000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "VideoTool-Lightoo-Android")
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val release = org.json.JSONObject(json)
                val assets = release.getJSONArray("assets")
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    // Must match the signed APK filename produced by .github/workflows/build.yml.
                    if (asset.optString("name").equals("VideoTool-release.apk", true)) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                @Suppress("DEPRECATION")
                val localCode = packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
                val releaseBody = release.optString("body")
                val remoteCode = Regex("""versionCode\s*:\s*(\d+)""")
                    .find(releaseBody)?.groupValues?.get(1)?.toLongOrNull()
                ui.post {
                    if (remoteCode != null && remoteCode > localCode) {
                        if (apkUrl.isNullOrBlank()) {
                            dismissLightooSplash()
                            toast("يوجد تحديث جديد، لكن ملف APK غير موجود في إصدار GitHub الأخير.")
                        } else {
                            requiredUpdateUrl = apkUrl
                            showMandatoryUpdateDialog(apkUrl)
                        }
                    } else {
                        dismissLightooSplash()
                    }
                }
            } catch (_: Exception) {
                // If GitHub is temporarily unreachable, allow offline use after showing the brand screen.
                ui.post {
                    dismissLightooSplash()
                    toast("تعذر فحص التحديثات الآن. يمكنك المحاولة عند توفر الإنترنت.")
                }
            }
        }.start()
    }

    private fun showMandatoryUpdateDialog(url: String) {
        if (isFinishing || updatePromptShowing || updateDownloading) return
        updatePromptShowing = true
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
        }
        panel.addView(TextView(this).apply {
            text = "يتوفر تحديث جديد من LIGHTOO. سيتم تنزيله داخل VideoTool، وبعد اكتمال التنزيل يمكنك تثبيته."
            textSize = 15f
            setTextColor(ink)
        })
        updateProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        panel.addView(updateProgress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(12)).apply { topMargin = dp(18) })
        updateStatus = TextView(this).apply {
            text = "جاهز لبدء التنزيل"
            textSize = 13f
            setTextColor(muted)
            setPadding(0, dp(10), 0, dp(8))
        }
        panel.addView(updateStatus)
        updateInstallButton = Button(this).apply {
            text = "تثبيت التحديث"
            isEnabled = false
            visibility = View.GONE
            setOnClickListener {
                val uri = downloadedUpdateUri ?: return@setOnClickListener
                if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                    pendingInstallUri = uri
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } else {
                    pendingInstallUri = null
                    launchInstaller(uri)
                }
            }
        }
        panel.addView(updateInstallButton)
        val dialog = AlertDialog.Builder(this)
            .setTitle("تحديث VideoTool")
            .setView(panel)
            .setCancelable(false)
            .setNegativeButton("إغلاق", null)
            .setPositiveButton("بدء التحميل", null)
            .create()
        updateDialog = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                updatePromptShowing = false
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                downloadUpdateInApp(url)
            }
        }
        dialog.setOnDismissListener { updatePromptShowing = false }
        dialog.show()
    }

    private fun downloadUpdateInApp(url: String) {
        if (updateDownloading) return
        updateDownloading = true
        updateStatus?.text = "جارٍ الاتصال بخادم التحديث..."
        Thread {
            var connection: java.net.HttpURLConnection? = null
            try {
                connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "VideoTool-Lightoo-Android")
                }
                connection.connect()
                if (connection.responseCode !in 200..299) throw IllegalStateException("HTTP ${connection.responseCode}")
                val total = connection.contentLengthLong
                val apk = File(cacheDir, "videotool-update.apk")
                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(apk).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloaded += count
                            val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else -1
                            ui.post {
                                updateProgress?.isIndeterminate = percent < 0
                                if (percent >= 0) updateProgress?.progress = percent
                                updateStatus?.text = if (percent >= 0) "جارٍ تحميل الإصدار الجديد... $percent%"
                                    else "جارٍ تحميل الإصدار الجديد... ${downloaded / 1024} KB"
                            }
                        }
                        output.flush()
                    }
                }
                if (!apk.exists() || apk.length() < 1024) throw IllegalStateException("ملف التحديث غير مكتمل")
                val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
                ui.post {
                    downloadedUpdateUri = apkUri
                    updateDownloading = false
                    updateProgress?.isIndeterminate = false
                    updateProgress?.progress = 100
                    updateStatus?.text = "اكتمل تحميل التحديث. اضغط تثبيت للمتابعة."
                    updateInstallButton?.visibility = View.VISIBLE
                    updateInstallButton?.isEnabled = true
                    updateDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.visibility = View.GONE
                }
            } catch (e: Exception) {
                ui.post {
                    updateDownloading = false
                    updateStatus?.text = "فشل تحميل التحديث: ${e.message ?: "خطأ غير معروف"}"
                    updateDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                        text = "إعادة المحاولة"
                        isEnabled = true
                    }
                    updateProgress?.progress = 0
                }
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private fun launchInstaller(apkUri: Uri) {
        try {
            val install = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(install)
        } catch (e: Exception) {
            toast("تعذر فتح مثبت التحديث: ${e.message}")
            requiredUpdateUrl?.let { showMandatoryUpdateDialog(it) }
        }
    }

}
