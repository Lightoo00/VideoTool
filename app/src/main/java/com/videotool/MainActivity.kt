@file:OptIn(UnstableApi::class)

package com.videotool

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import java.util.Locale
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
import android.media.MediaMuxer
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
    private var convKey = "mp4_h264"  // selected output format of the Convert tool
    private var convVq = 1            // convert video quality: 0 high, 1 medium, 2 small
    private var gifIdx = 1            // gif width: 0 = 320, 1 = 480, 2 = 640
    private var srcExt = ""
    private var pendingNote = ""
    private var cropIdx = 0
    private var planMode = 0         // 0 = smart, 1 = target size, 2 = manual
    private var targetMb = 25f
    private var manualRes = 0
    private var manualBr = 1
    private var enhance = 0          // 0 off, 1 light, 2 strong
    private var audioClean = false
    private var hevc = false
    private var audioKbps = 128
    private var busy = false
    @Volatile private var cancelled = false
    private var transformer: Transformer? = null
    private var tempOut: File? = null
    private var tempExtra: File? = null

    private val weak by lazy { isWeakDevice(this) }

    private val vFormats: List<Pair<String, String>> by lazy {
        val l = mutableListOf("mp4_h264" to "MP4 (H.264)")
        if (hevcOk) l.add("mp4_h265" to "MP4 (H.265)")
        l.add("mp4_mute" to tr("MP4 بدون صوت"))
        if (Build.VERSION.SDK_INT >= 26) l.add("3gp" to "3GP")
        l.add("gif" to tr("GIF متحرك"))
        l
    }
    private val aFormats: List<Pair<String, String>> by lazy {
        val l = mutableListOf("m4a" to "M4A (AAC)", "aac" to "AAC (ADTS)")
        if (opusSupported()) l.add("opus" to "OGG (Opus)")
        l.add("wav" to "WAV")
        l.add("aiff" to "AIFF")
        l
    }
    private val hevcOk by lazy { hasEncoder("video/hevc") }

    private lateinit var videoView: PlayerView
    private var player: ExoPlayer? = null
    private lateinit var homePanel: LinearLayout
    private lateinit var editorHeader: LinearLayout
    private lateinit var pickButton: LinearLayout
    private lateinit var pickTitle: TextView
    private lateinit var pickHint: TextView
    private lateinit var heroBox: View
    private lateinit var settingsPanel: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var infoRow: LinearLayout
    private var activeTool = "trim"
    private val updater by lazy {
        Updater(
            act = this, ui = ui,
            dp = { dp(it) }, ink = { ink }, muted = { muted },
            onClear = { dismissLightooSplash() },
            toast = { toast(it) },
        )
    }
    private var startupOverlay: View? = null
    private lateinit var infoText: TextView
    private lateinit var nameInput: EditText
    private lateinit var summaryText: TextView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var startBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var mediaBox: LinearLayout
    // One self-contained options panel per tool.
    private lateinit var timeBox: LinearLayout
    private lateinit var panelTrim: LinearLayout
    private lateinit var panelCompress: LinearLayout
    private lateinit var panelConvert: LinearLayout
    private lateinit var panelEnhance: LinearLayout
    private lateinit var gTarget: LinearLayout
    private lateinit var gManual: LinearLayout
    private lateinit var gM4a: LinearLayout
    private lateinit var gVq: LinearLayout
    private lateinit var gGif: LinearLayout
    private lateinit var vFmtBox: LinearLayout
    private lateinit var videoFmtChips: Chips
    private lateinit var audioFmtChips: Chips
    private val cleanBoxes = mutableListOf<CheckBox>()
    private lateinit var cropChips: Chips
    private lateinit var planChips: Chips
    private var codecChips: Chips? = null
    private lateinit var enhanceChips: Chips
    private lateinit var enhanceImageBox: LinearLayout
    private lateinit var startCtl: TimeCtl
    private lateinit var endCtl: TimeCtl

    // ------------------------------------------------------------------ UI helpers + persistent appearance settings
    private val prefs by lazy { getSharedPreferences("videotool_preferences", Context.MODE_PRIVATE) }
    private val themeMode: String get() = prefs.getString("theme_mode", "midnight") ?: "midnight"
    private val accentName: String get() = prefs.getString("accent_color", "blue") ?: "blue"
    private val compactUi: Boolean get() = prefs.getBoolean("compact_ui", false)

    private fun themeBg(m: String): Int = when (m) {
        "oled" -> Color.rgb(0, 0, 0)
        "light" -> Color.rgb(245, 247, 252)
        else -> Color.rgb(10, 16, 31)
    }
    private fun themePanelOf(m: String): Int = when (m) {
        "oled" -> Color.rgb(14, 14, 17)
        "light" -> Color.rgb(255, 255, 255)
        else -> Color.rgb(20, 30, 51)
    }
    private fun themeSoftOf(m: String): Int = when (m) {
        "oled" -> Color.rgb(27, 27, 32)
        "light" -> Color.rgb(232, 237, 246)
        else -> Color.rgb(27, 40, 66)
    }
    private fun accentOf(n: String): Int = when (n) {
        "violet" -> Color.rgb(151, 104, 255)
        "teal" -> Color.rgb(0, 180, 160)
        "amber" -> Color.rgb(239, 164, 52)
        "rose" -> Color.rgb(235, 91, 133)
        else -> Color.rgb(48, 137, 255)
    }
    private val bg: Int get() = themeBg(themeMode)
    private val panel: Int get() = themePanelOf(themeMode)
    private val panelSoft: Int get() = themeSoftOf(themeMode)
    private val accent: Int get() = accentOf(accentName)
    private val ink: Int get() = if (themeMode == "light") Color.rgb(28, 38, 56) else Color.rgb(238, 244, 255)
    private val muted: Int get() = if (themeMode == "light") Color.rgb(93, 106, 128) else Color.rgb(160, 177, 204)

    private fun dp(v: Int) = (v * resources.displayMetrics.density * if (compactUi) 0.92f else 1f).toInt()

    private val outline: Int get() = if (themeMode == "light") Color.rgb(222, 228, 240) else Color.argb(40, 255, 255, 255)

    private fun rounded(color: Int, radius: Int = 18, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    private fun styleCard(v: LinearLayout) {
        v.background = rounded(panel, 20, outline)
        v.setPadding(dp(14), dp(6), dp(14), dp(14))
    }

    private fun addCard(parent: LinearLayout, v: View) {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        parent.addView(v, lp)
    }

    private fun pill(t: String) = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(ink)
        background = rounded(panelSoft, 14)
        setPadding(dp(10), dp(5), dp(10), dp(5))
    }

    private fun setPickCompact(on: Boolean) {
        pickHint.visibility = if (on) View.GONE else View.VISIBLE
        pickTitle.text = if (on) tr("⟳  تغيير الملف") else tr("اختر فيديو أو ملف صوت")
        val v = if (on) 10 else 26
        pickButton.setPadding(dp(16), dp(v), dp(16), dp(v))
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
        minHeight = dp(54)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        elevation = dp(2).toFloat()
        setOnClickListener { onClick() }
    }

    private fun addGap(parent: LinearLayout, height: Int = 10) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun status(m: String) {
        statusText.text = m
        statusText.visibility = if (m.isBlank()) View.GONE else View.VISIBLE
        statusText.setTextColor(when {
            m.startsWith(tr("تم الحفظ")) -> Color.rgb(72, 199, 142)
            m.startsWith(tr("فشل")) || m.startsWith(tr("تعذر")) -> Color.rgb(240, 100, 110)
            else -> ink
        })
    }

    private inner class Chips(labels: List<String>, initial: Int, private val onSel: (Int) -> Unit) {
        private var selected = -1
        private val pills = ArrayList<TextView>()
        val view = HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false }

        init {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, dp(6))
            }
            labels.forEachIndexed { i, l ->
                val t = TextView(this@MainActivity).apply {
                    text = l
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(15), dp(10), dp(15), dp(10))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { if (!busy) select(i) }
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.marginEnd = dp(8)
                row.addView(t, lp)
                pills.add(t)
            }
            view.addView(row)
            selected = initial
            paint()
        }

        private fun paint() {
            pills.forEachIndexed { i, t ->
                val on = i == selected
                t.background = if (on) rounded(accent, 20) else rounded(panelSoft, 20, outline)
                t.setTextColor(if (on) Color.WHITE else ink)
                t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        fun select(i: Int) {
            if (i == selected) return
            selected = i
            paint()
            onSel(i)
        }

        fun clear() {
            selected = -1
            paint()
        }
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
            row.addView(small(tr("من المعاينة"), null))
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
    // ------------------------------------------------------------------ settings page
    private fun applyPref(change: (android.content.SharedPreferences.Editor) -> Unit) {
        val e = prefs.edit()
        change(e)
        e.putBoolean("open_settings", true)
        e.apply()
        recreate()
    }

    private fun selectedBg(selected: Boolean, radius: Int = 18): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            if (selected) {
                setColor(Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent)))
                setStroke(dp(2), accent)
            } else {
                setColor(panelSoft)
                setStroke(dp(1).coerceAtLeast(1), outline)
            }
        }

    private fun settingsCard(icon: String, title: String, hint: String): LinearLayout {
        val card = vbox().apply {
            background = rounded(panel, 22, outline)
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = icon
            textSize = 18f
            gravity = Gravity.CENTER
            background = rounded(Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent)), 12)
        }, LinearLayout.LayoutParams(dp(38), dp(38)))
        val tx = vbox().apply { setPadding(dp(12), 0, dp(12), 0) }
        tx.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        })
        tx.addView(TextView(this).apply {
            text = hint
            textSize = 12f
            setTextColor(muted)
        })
        head.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(head)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        settingsPanel.addView(card, lp)
        return card
    }

    private fun evenRow(card: LinearLayout, views: List<View>, gap: Int = 8, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        views.forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(0, height, 1f)
            if (i > 0) lp.marginStart = dp(gap)
            row.addView(v, lp)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(14)
        card.addView(row, lp)
    }

    private fun showSettings() {
        if (busy) { toast(tr("انتظر انتهاء المعالجة أولاً")); return }
        player?.pause()
        homePanel.visibility = View.GONE
        heroBox.visibility = View.GONE
        mediaBox.visibility = View.GONE
        pickButton.visibility = View.GONE
        bottomBar.visibility = View.GONE
        editorHeader.visibility = View.VISIBLE
        (editorHeader.getChildAt(1) as TextView).text = L("الإعدادات والتخصيص", "Settings & personalization")
        buildSettingsPanel()
        settingsPanel.visibility = View.VISIBLE
    }

    // One donation entry for the home screen (card number stays hidden until tapped).
    private fun donateRow(m: Donate.Method): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(panel, 20, outline)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply { text = m.icon; textSize = 20f })
        val tx = vbox().apply { setPadding(dp(12), 0, dp(8), 0) }
        tx.addView(TextView(this).apply {
            text = L("تبرع", "Donate")
            textSize = 15f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        })
        val hint = TextView(this).apply {
            text = if (m.isLink) m.title else L("اضغط لإظهار رقم البطاقة", "Tap to show the card number")
            textSize = 12f
            setTextColor(muted)
        }
        tx.addView(hint)
        head.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val arrow = TextView(this).apply {
            text = if (m.isLink) "↗" else "▾"
            textSize = 14f
            setTextColor(accent)
        }
        head.addView(arrow)
        row.addView(head)

        if (m.isLink) {
            row.setOnClickListener {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.value))) }
                catch (e: Exception) { toast(L("تعذر فتح الرابط", "Couldn't open the link")) }
            }
        } else {
            // hidden until tapped
            val reveal = vbox().apply {
                visibility = View.GONE
                setPadding(0, dp(12), 0, 0)
            }
            reveal.addView(TextView(this).apply {
                text = m.title
                textSize = 12f
                setTextColor(muted)
            })
            reveal.addView(TextView(this).apply {
                text = m.value
                textSize = 20f
                setTextColor(ink)
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextIsSelectable(true)
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                textDirection = View.TEXT_DIRECTION_LTR
                setPadding(0, dp(4), 0, dp(10))
            })
            reveal.addView(TextView(this).apply {
                text = L("نسخ الرقم", "Copy number")
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                background = rounded(accent, 14)
                setPadding(dp(12), dp(11), dp(12), dp(11))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText(m.title, m.value.replace(" ", "")))
                    toast(L("تم نسخ رقم البطاقة", "Card number copied"))
                }
            })
            row.addView(reveal)
            row.setOnClickListener {
                val show = reveal.visibility != View.VISIBLE
                reveal.visibility = if (show) View.VISIBLE else View.GONE
                arrow.text = if (show) "▴" else "▾"
                hint.text = if (show) L("اضغط للإخفاء", "Tap to hide") else L("اضغط لإظهار رقم البطاقة", "Tap to show the card number")
            }
        }
        return row
    }

    private fun buildSettingsPanel() {
        settingsPanel.removeAllViews()

        // ---- banner
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradient()
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        banner.addView(ImageView(this).apply {
            setImageResource(com.videotool.R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        val bt = vbox().apply { setPadding(dp(14), 0, dp(14), 0) }
        bt.addView(TextView(this).apply {
            text = L("اجعله يشبهك", "Make it yours")
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        bt.addView(TextView(this).apply {
            text = L("التغييرات تُطبَّق فوراً وتُحفظ تلقائياً", "Changes apply instantly and are saved automatically")
            textSize = 12f
            setTextColor(Color.rgb(224, 236, 255))
        })
        banner.addView(bt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        settingsPanel.addView(banner)

        // ---- language
        val langCard = settingsCard("🌐", L("اللغة", "Language"), L("لغة التطبيق بالكامل", "The language of the whole app"))
        fun langTile(flag: String, name: String, sub: String, code: String): View {
            val on = Lang.code == code
            val t = vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                background = selectedBg(on)
                setPadding(dp(8), dp(14), dp(8), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { if (!on) applyPref { it.putString("lang", code) } }
            }
            t.addView(TextView(this).apply {
                text = flag
                textSize = 40f
                gravity = Gravity.CENTER
            })
            t.addView(TextView(this).apply {
                text = name
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6), 0, 0)
            })
            t.addView(TextView(this).apply {
                text = if (on) "✓  $sub" else sub
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (on) accent else muted)
            })
            return t
        }
        evenRow(langCard, listOf(
            langTile("\uD83C\uDDEE\uD83C\uDDF6", "العربية", L("العراق", "Iraq"), "ar"),
            langTile("\uD83C\uDDFA\uD83C\uDDF8", "English", L("الولايات المتحدة", "United States"), "en"),
        ))

        // ---- theme (mini phone mock-ups)
        val themeCard = settingsCard("🎨", L("المظهر", "Theme"), L("اختر الأجواء التي تريحك", "Pick the mood that suits you"))
        fun themeTile(mode: String, label: String): View {
            val on = themeMode == mode
            val wrap = vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                setOnClickListener { if (!on) applyPref { it.putString("theme_mode", mode) } }
            }
            val mock = vbox().apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(themeBg(mode))
                    if (on) setStroke(dp(3), accent) else setStroke(dp(1).coerceAtLeast(1), outline)
                }
                setPadding(dp(9), dp(9), dp(9), dp(9))
            }
            mock.addView(View(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(accent, Color.argb(255, (Color.red(accent) * 0.7f).toInt(), (Color.green(accent) * 0.7f).toInt(), (Color.blue(accent) * 0.8f).toInt()))).apply {
                    cornerRadius = dp(6).toFloat()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)))
            repeat(2) {
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18))
                lp.topMargin = dp(7)
                mock.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6).toFloat()
                        setColor(themePanelOf(mode))
                        setStroke(dp(1).coerceAtLeast(1), if (mode == "light") Color.rgb(222, 228, 240) else Color.argb(30, 255, 255, 255))
                    }
                }, lp)
            }
            val lp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104))
            wrap.addView(mock, lp2)
            wrap.addView(TextView(this).apply {
                text = if (on) "✓ $label" else label
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (on) accent else ink)
                setTypeface(typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
                setPadding(0, dp(8), 0, 0)
            })
            return wrap
        }
        evenRow(themeCard, listOf(
            themeTile("midnight", L("ليلي", "Midnight")),
            themeTile("oled", L("أسود OLED", "OLED Black")),
            themeTile("light", L("فاتح", "Light")),
        ), 10)

        // ---- accent colors
        val colorCard = settingsCard("✨", L("اللون الرئيسي", "Accent color"), L("لون الأزرار والتفاصيل", "Colors buttons and highlights"))
        val accents = listOf(
            Triple("blue", "أزرق كهربائي", "Electric blue"),
            Triple("violet", "بنفسجي", "Violet"),
            Triple("teal", "تركوازي", "Teal"),
            Triple("amber", "ذهبي", "Amber"),
            Triple("rose", "وردي", "Rose"),
        )
        val swatches = accents.map { (key, ar, en) ->
            val on = accentName == key
            val holder = FrameLayout(this).apply {
                isClickable = true
                isFocusable = true
                contentDescription = L(ar, en)
                setOnClickListener { if (!on) applyPref { it.putString("accent_color", key) } }
            }
            val dot = TextView(this).apply {
                text = if (on) "✓" else ""
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentOf(key))
                    if (on) setStroke(dp(3), ink)
                }
            }
            holder.addView(dot, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER))
            holder as View
        }
        evenRow(colorCard, swatches, 4, dp(54))
        val chosen = accents.firstOrNull { it.first == accentName } ?: accents[0]
        colorCard.addView(TextView(this).apply {
            text = L(chosen.second, chosen.third)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(muted)
            setPadding(0, dp(8), 0, 0)
        })

        // ---- density (segmented control)
        val densityCard = settingsCard("📐", L("كثافة الواجهة", "Interface density"), L("المسافات والأحجام", "Spacing and sizes"))
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(panelSoft, 16, outline)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        fun segment(label: String, compact: Boolean) {
            val on = compactUi == compact
            seg.addView(TextView(this).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(if (on) Color.WHITE else ink)
                setTypeface(typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
                background = if (on) rounded(accent, 13) else null
                setPadding(dp(8), dp(11), dp(8), dp(11))
                isClickable = true
                isFocusable = true
                setOnClickListener { if (!on) applyPref { it.putBoolean("compact_ui", compact) } }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        segment(L("مريحة", "Comfortable"), false)
        segment(L("مضغوطة", "Compact"), true)
        val segLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        segLp.topMargin = dp(14)
        densityCard.addView(seg, segLp)

        // ---- reset + about
        val reset = TextView(this).apply {
            text = L("↺  استعادة الإعدادات الافتراضية", "↺  Restore default settings")
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(240, 100, 110))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1).coerceAtLeast(1), Color.argb(140, 240, 100, 110))
            }
            setPadding(dp(12), dp(14), dp(12), dp(14))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val keepLang = Lang.code
                applyPref { it.clear(); it.putString("lang", keepLang) }
            }
        }
        val resetLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        resetLp.topMargin = dp(16)
        settingsPanel.addView(reset, resetLp)
        settingsPanel.addView(TextView(this).apply {
            text = "VideoTool $version  •  by LIGHTOO"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(muted)
            setPadding(0, dp(14), 0, dp(6))
        })
    }

    // ------------------------------------------------------------------ lifecycle
    override fun attachBaseContext(newBase: Context) {
        val code = newBase.getSharedPreferences("videotool_preferences", Context.MODE_PRIVATE)
            .getString("lang", "en") ?: "en"
        Lang.code = code
        val loc = if (code == "ar") Locale("ar", "IQ") else Locale("en", "US")
        val cfg = Configuration(newBase.resources.configuration)
        cfg.setLocale(loc)
        cfg.setLayoutDirection(loc)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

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

        val outer = vbox().apply { setBackgroundColor(bg) }

        // ---- top bar (tool pages only): back + title
        editorHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(18), dp(6))
        }
        val rtl = isArabic()
        val backBtn = TextView(this).apply {
            text = if (rtl) "→" else "←"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(ink)
            background = rounded(panelSoft, 14, outline)
            isClickable = true
            isFocusable = true
            contentDescription = tr("رجوع")
            setOnClickListener { showHome() }
        }
        editorHeader.addView(backBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        editorHeader.addView(TextView(this).apply {
            text = ""
            textSize = 19f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), 0, 0, 0)
        })
        outer.addView(editorHeader)

        val root = vbox().apply { setPadding(dp(18), dp(14), dp(18), dp(24)) }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            clipToPadding = false
            addView(root)
        }
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- sticky action bar (shown when a file is loaded)
        bottomBar = vbox().apply {
            visibility = View.GONE
            background = rounded(panel, 22, outline)
            setPadding(dp(16), dp(10), dp(16), dp(12))
        }
        val bbParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        bbParams.setMargins(dp(10), dp(4), dp(10), dp(10))
        outer.addView(bottomBar, bbParams)
        setContentView(outer)

        // ---- Branded header (home only)
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradient()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        heroBox = hero
        val logo = ImageView(this).apply {
            setImageResource(com.videotool.R.mipmap.ic_launcher)
            contentDescription = "VideoTool app icon"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        hero.addView(logo, LinearLayout.LayoutParams(dp(60), dp(60)))
        val brandText = vbox().apply { setPadding(dp(13), 0, 0, 0) }
        brandText.addView(TextView(this).apply {
            text = "VideoTool"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        brandText.addView(TextView(this).apply {
            text = tr("قص • ضغط • تحويل • تحسين")
            textSize = 13f
            setTextColor(Color.rgb(220, 234, 255))
        })
        hero.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val settingsButton = TextView(this).apply {
            text = "⚙"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(Color.argb(48, 255, 255, 255), 14)
            isClickable = true
            isFocusable = true
            contentDescription = tr("الإعدادات والتخصيص")
            setOnClickListener { showSettings() }
        }
        hero.addView(settingsButton, LinearLayout.LayoutParams(dp(46), dp(46)))
        root.addView(hero)

        // ---- Home: 2x2 grid of tool tiles
        homePanel = vbox()
        homePanel.addView(tv(tr("ماذا تريد أن تفعل؟"), 21f, true))
        homePanel.addView(tv(tr("اختر أداة، ثم اختر الملف الذي تريد العمل عليه."), 13f))
        fun tile(icon: String, title: String, subtitle: String, color: Int, key: String): View {
            val card = vbox().apply {
                background = rounded(panel, 20, outline)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                minimumHeight = dp(138)
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(key) }
            }
            card.addView(TextView(this).apply {
                text = icon
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(color)
                background = rounded(Color.argb(38, Color.red(color), Color.green(color), Color.blue(color)), 14)
            }, LinearLayout.LayoutParams(dp(50), dp(50)))
            card.addView(TextView(this).apply {
                text = title
                textSize = 16f
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(12), 0, dp(2))
            })
            card.addView(TextView(this).apply {
                text = subtitle
                textSize = 12f
                setTextColor(muted)
                setLineSpacing(dp(2).toFloat(), 1f)
            })
            return card
        }
        fun tileRow(a: View, b: View) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val la = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(6) }
            val lb = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(6) }
            row.addView(a, la)
            row.addView(b, lb)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(12)
            homePanel.addView(row, lp)
        }
        tileRow(
            tile("✂", tr("قص الفيديو"), tr("حدد البداية والنهاية، ويُحفظ بنفس الصيغة والجودة"), Color.rgb(255, 184, 77), "trim"),
            tile("▣", tr("ضغط الفيديو"), tr("قلل الحجم مع التحكم بالدقة والجودة"), Color.rgb(63, 180, 255), "compress"),
        )
        tileRow(
            tile("⇄", tr("تحويل الصيغ"), tr("حوّل الفيديو أو الصوت إلى صيغ متعددة"), Color.rgb(91, 218, 164), "convert"),
            tile("✦", tr("تحسين"), tr("تحسين الصورة وتنظيف الصوت"), Color.rgb(185, 132, 255), "enhance"),
        )
        // ---- tagline + donation, under the tools
        homePanel.addView(TextView(this).apply {
            text = L("مجاناً للجميع", "Free for everyone")
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(2))
        })
        Donate.methods.forEach { m ->
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(12)
            homePanel.addView(donateRow(m), lp)
        }
        val homeParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        homeParams.topMargin = dp(14)
        root.addView(homePanel, homeParams)
        settingsPanel = vbox().apply { visibility = View.GONE }
        root.addView(settingsPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        // ---- file picker (dashed drop-zone style)
        pickButton = vbox().apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(Color.argb(18, Color.red(accent), Color.green(accent), Color.blue(accent)))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(2), accent, dp(8).toFloat(), dp(6).toFloat())
            }
            setOnClickListener { pick() }
        }
        pickButton.addView(TextView(this).apply {
            text = "＋"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(accent)
        })
        pickTitle = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        }
        pickHint = TextView(this).apply {
            text = tr("فيديو أو صوت من جهازك")
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(muted)
            setPadding(0, dp(4), 0, 0)
        }
        pickButton.addView(pickTitle)
        pickButton.addView(pickHint)
        setPickCompact(false)
        val pickParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pickParams.topMargin = dp(4)
        root.addView(pickButton, pickParams)

        mediaBox = vbox().apply { visibility = View.GONE }
        val mediaParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mediaParams.topMargin = dp(4)
        root.addView(mediaBox, mediaParams)

        // ---- preview card
        val previewBox = vbox()
        previewBox.background = rounded(panel, 20, outline)
        previewBox.setPadding(dp(10), dp(10), dp(10), dp(10))
        videoView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            useController = true
            controllerAutoShow = true
        }
        previewBox.addView(videoView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210)))
        val infoScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        infoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(2))
        }
        infoScroll.addView(infoRow)
        previewBox.addView(infoScroll)
        infoText = tv("", 12f)
        previewBox.addView(infoText)
        mediaBox.addView(previewBox)

        // ---- output name card
        val nameBox = vbox()
        styleCard(nameBox)
        nameBox.addView(tv(tr("اسم الملف الناتج"), 15f, true))
        nameInput = EditText(this).apply {
            hint = tr("مثال: video_edited")
            setHintTextColor(muted)
            setTextColor(ink)
            textSize = 14f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(panelSoft, 12)
            setPadding(dp(13), dp(10), dp(13), dp(10))
        }
        nameBox.addView(nameInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
        addCard(mediaBox, nameBox)

        // ---- time range (Trim, and Convert -> GIF)
        timeBox = vbox()
        timeBox.addView(tv(tr("تحديد المقطع"), 15f, true))
        startCtl = TimeCtl(tr("البداية"), true)
        endCtl = TimeCtl(tr("النهاية"), false)
        timeBox.addView(startCtl.root)
        timeBox.addView(endCtl.root)
        styleCard(timeBox)
        addCard(mediaBox, timeBox)

        // ---- one card per tool
        panelTrim = buildTrimPanel()
        panelCompress = buildCompressPanel()
        panelConvert = buildConvertPanel()
        panelEnhance = buildEnhancePanel()
        for (pnl in listOf(panelTrim, panelCompress, panelConvert, panelEnhance)) {
            styleCard(pnl)
            addCard(mediaBox, pnl)
        }

        summaryText = tv("", 13f)
        summaryText.setTextColor(ink)
        summaryText.background = rounded(Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent)), 16,
            Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)))
        summaryText.setPadding(dp(14), dp(12), dp(14), dp(12))
        addCard(mediaBox, summaryText)
        mediaBox.addView(tv(tr("تبقى الملفات محفوظة في مجلد VideoTool داخل Movies أو Music أو Pictures."), 12f))

        // ---- sticky bottom bar content
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(accent)
            visibility = View.GONE
        }
        bottomBar.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
        statusText = tv("", 13f, true)
        statusText.maxLines = 5
        statusText.visibility = View.GONE
        bottomBar.addView(statusText)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = btn(tr("ابدأ")) { startExport() }
        actions.addView(startBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cancelBtn = btn(tr("إلغاء")) { cancelExport() }.apply {
            visibility = View.GONE
            background = rounded(Color.rgb(155, 55, 70), 16)
        }
        val cancelLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        cancelLp.marginStart = dp(8)
        actions.addView(cancelBtn, cancelLp)
        bottomBar.addView(actions)

        if (prefs.getBoolean("open_settings", false)) {
            prefs.edit().remove("open_settings").apply()
            showSettings()
        } else if (!prefs.contains("lang")) {
            // First launch: let the user pick a language before anything else.
            showLanguageChooser()
        } else {
            showLightooSplash()
            updater.check()
        }
    }

    // ------------------------------------------------------------------ back button / gesture
    private var lastBackMs = 0L

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        // Language picker or splash on screen: behave normally.
        if (langChooser != null || startupOverlay != null) { super.onBackPressed(); return }
        // Never leave the app while a job is running.
        if (busy) { toast(tr("انتظر انتهاء المعالجة أولاً")); return }
        // Tool page / settings -> one step back to the home screen (same as the arrow button).
        if (editorHeader.visibility == View.VISIBLE) { showHome(); return }
        // Home: require a second press so the app isn't closed by accident.
        val now = System.currentTimeMillis()
        if (now - lastBackMs < 2000) {
            super.onBackPressed()
        } else {
            lastBackMs = now
            toast(L("اضغط رجوع مرة أخرى للخروج", "Press back again to exit"))
        }
    }

    override fun onResume() {
        super.onResume()
        updater.onResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopNeon()
        transformer?.cancel()
        tempOut?.delete()
        tempExtra?.delete()
        if (::videoView.isInitialized) videoView.player = null
        player?.release()
        player = null
    }

    // ------------------------------------------------------------------ per-tool option panels
    private fun cleanCheck(label: String): CheckBox = CheckBox(this).apply {
        text = label
        setTextColor(ink)
        buttonTintList = ColorStateList.valueOf(accent)
        setOnCheckedChangeListener { _, c -> audioClean = c }
        cleanBoxes.add(this)
    }

    /** Trim: nothing to choose. Time range lives in timeBox; output keeps the source format. */
    private fun buildTrimPanel(): LinearLayout {
        val p = vbox()
        p.addView(tv(tr("يُحفظ المقطع بنفس صيغة الفيديو الأصلي وبنفس جودته، بدون إعادة ترميز كلما كان ذلك ممكناً. يبدأ القص من أقرب إطار رئيسي قبل النقطة التي حددتها."), 12f))
        return p
    }

    /** Compress: aspect ratio, plan (smart / target size / manual) and codec. */
    private fun buildCompressPanel(): LinearLayout {
        val p = vbox()
        p.addView(tv(tr("نسبة الأبعاد"), 15f, true))
        cropChips = Chips(cropOpts.map { it.label }, 0) { cropIdx = it; updateSummary() }
        p.addView(cropChips.view)

        p.addView(tv(tr("طريقة الضغط"), 15f, true))
        planChips = Chips(listOf(tr("ذكي تلقائي"), tr("حجم مستهدف"), tr("يدوي")), 0) { planMode = it; refreshUi() }
        p.addView(planChips.view)

        gTarget = vbox()
        gTarget.addView(EditText(this).apply {
            hint = tr("الحجم المطلوب بالميجابايت")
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
        p.addView(gTarget)

        gManual = vbox()
        gManual.addView(tv(tr("الدقة"), 14f, true))
        gManual.addView(Chips(manualResLabels, 0) { manualRes = it; updateSummary() }.view)
        gManual.addView(tv(tr("معدل البت"), 14f, true))
        gManual.addView(Chips(manualBrLabels, 1) { manualBr = it; updateSummary() }.view)
        p.addView(gManual)

        if (hevcOk) {
            p.addView(tv(tr("ترميز الفيديو"), 15f, true))
            codecChips = Chips(listOf(tr("H.264 متوافق"), tr("H.265 أصغر")), 0) {
                hevc = it == 1
                updateSummary()
            }
            p.addView(codecChips!!.view)
        }
        return p
    }

    /** Convert: pick any output format for video or audio. */
    private fun buildConvertPanel(): LinearLayout {
        val p = vbox()
        vFmtBox = vbox()
        vFmtBox.addView(tv(tr("تحويل إلى فيديو"), 15f, true))
        videoFmtChips = Chips(vFormats.map { it.second }, 0) { i -> setConvKey(vFormats[i].first, true) }
        vFmtBox.addView(videoFmtChips.view)
        p.addView(vFmtBox)

        p.addView(tv(tr("تحويل إلى صوت (أو استخراج الصوت من الفيديو)"), 15f, true))
        audioFmtChips = Chips(aFormats.map { it.second }, 0) { i -> setConvKey(aFormats[i].first, false) }
        audioFmtChips.clear()
        p.addView(audioFmtChips.view)

        gVq = vbox()
        gVq.addView(tv(tr("جودة الفيديو"), 15f, true))
        gVq.addView(Chips(listOf(tr("عالية (قريبة من الأصل)"), tr("متوسطة"), tr("صغيرة الحجم")), 1) {
            convVq = it
            updateSummary()
        }.view)
        p.addView(gVq)

        gM4a = vbox()
        gM4a.addView(tv(tr("جودة الصوت (kbps)"), 15f, true))
        gM4a.addView(Chips(listOf("64 kbps", "128 kbps", "192 kbps", "256 kbps"), 1) {
            audioKbps = listOf(64, 128, 192, 256)[it]
            updateSummary()
        }.view)
        p.addView(gM4a)

        gGif = vbox()
        gGif.addView(tv(tr("حجم الـ GIF"), 15f, true))
        gGif.addView(Chips(listOf(tr("صغير 320"), tr("متوسط 480"), tr("كبير 640")), 1) {
            gifIdx = it
            updateSummary()
        }.view)
        p.addView(gGif)
        return p
    }

    private fun setConvKey(key: String, fromVideoGroup: Boolean) {
        convKey = key
        if (fromVideoGroup) audioFmtChips.clear() else videoFmtChips.clear()
        if (key != "gif") {
            val dur = src?.durMs ?: 0L
            startMs = 0L
            endMs = dur
            if (src != null) { startCtl.refresh(); endCtl.refresh() }
        }
        refreshUi()
    }

    /** Enhance: picture enhancement (video only) + audio cleanup. */
    private fun buildEnhancePanel(): LinearLayout {
        val p = vbox()
        enhanceImageBox = vbox()
        enhanceImageBox.addView(tv(tr("تحسين الصورة"), 15f, true))
        enhanceChips = Chips(listOf(tr("بدون"), tr("خفيف"), tr("قوي")), 1) { enhance = it; updateSummary() }
        enhanceImageBox.addView(enhanceChips.view)
        p.addView(enhanceImageBox)
        p.addView(cleanCheck(tr("تنظيف الصوت (تقليل الهمهمة والضوضاء الخفيفة)")))
        return p
    }

    private fun openTool(key: String) {
        activeTool = key
        homePanel.visibility = View.GONE
        heroBox.visibility = View.GONE
        editorHeader.visibility = View.VISIBLE
        pickButton.visibility = View.VISIBLE
        setPickCompact(false)
        mediaBox.visibility = View.GONE
        bottomBar.visibility = View.GONE
        status("")
        startBtn.text = when (key) { "trim" -> tr("ابدأ القص"); "compress" -> tr("ابدأ الضغط"); "convert" -> tr("ابدأ التحويل"); else -> tr("ابدأ التحسين") }
        val heading = when (key) {
            "trim" -> tr("قص الفيديو")
            "compress" -> tr("ضغط الفيديو")
            "convert" -> tr("تحويل الصيغ واستخراج الصوت")
            else -> tr("تحسين الفيديو والصوت")
        }
        (editorHeader.getChildAt(1) as TextView).text = heading
        // Every tool starts from its own clean defaults.
        audioClean = false
        cleanBoxes.forEach { it.isChecked = false }
        cropChips.select(0)
        planChips.select(0)
        codecChips?.select(0)
        enhanceChips.select(if (key == "enhance") 1 else 0)
        enhance = if (key == "enhance") 1 else 0
        hevc = false
        src?.let {
            startMs = 0L
            endMs = it.durMs
            startCtl.refresh()
            endCtl.refresh()
        }
        if (key == "convert") videoFmtChips.select(0)
        refreshUi()
    }

    private fun showHome() {
        if (busy) { toast(tr("انتظر انتهاء المعالجة أولاً")); return }
        player?.pause()
        mediaBox.visibility = View.GONE
        settingsPanel.visibility = View.GONE
        bottomBar.visibility = View.GONE
        editorHeader.visibility = View.GONE
        pickButton.visibility = View.GONE
        heroBox.visibility = View.VISIBLE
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
            toast(tr("تعذر قراءة الملف أو أنه قصير جداً"))
            return
        }
        uri = u
        src = s
        val originalName = displayName(u)
        srcExt = originalName.substringAfterLast('.', "").lowercase()
            .ifEmpty { extFromMime(contentResolver.getType(u)) }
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
        infoRow.removeAllViews()
        fun addPill(t: String) {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(6)
            infoRow.addView(pill(t), lp)
        }
        if (s.hasVideo) addPill("${s.w}×${s.h}")
        addPill(fmtTime(s.durMs))
        addPill(fmtSize(s.sizeBytes))
        if (s.bitrate > 0) addPill("${s.bitrate / 1000} kbps")
        if (srcExt.isNotEmpty()) addPill(srcExt.uppercase())
        val notes = StringBuilder()
        if (weak) notes.append(tr("جهازك محدود الموارد: الخطة الذكية تحدد الدقة بحد أقصى 720p والتحسين قد يكون بطيئاً."))
        if (!s.hasVideo) {
            if (notes.isNotEmpty()) notes.append("\n")
            notes.append(tr("ملف صوتي: خيارات الفيديو معطلة."))
        }
        infoText.text = notes.toString()
        infoText.visibility = if (notes.isEmpty()) View.GONE else View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        setPickCompact(true)
        status("")
        if (!s.hasVideo && vFormats.any { it.first == convKey }) audioFmtChips.select(0)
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
        val s = src ?: return
        val isTrim = activeTool == "trim"
        val isCompress = activeTool == "compress"
        val isConvert = activeTool == "convert"
        val isEnhance = activeTool == "enhance"

        timeBox.visibility = if (isTrim || (isConvert && convKey == "gif")) View.VISIBLE else View.GONE
        panelTrim.visibility = if (isTrim) View.VISIBLE else View.GONE
        panelCompress.visibility = if (isCompress && s.hasVideo) View.VISIBLE else View.GONE
        panelConvert.visibility = if (isConvert) View.VISIBLE else View.GONE
        panelEnhance.visibility = if (isEnhance) View.VISIBLE else View.GONE
        enhanceImageBox.visibility = if (s.hasVideo) View.VISIBLE else View.GONE
        gTarget.visibility = if (planMode == 1) View.VISIBLE else View.GONE
        gManual.visibility = if (planMode == 2) View.VISIBLE else View.GONE
        vFmtBox.visibility = if (s.hasVideo) View.VISIBLE else View.GONE
        gVq.visibility = if (convKey in setOf("mp4_h264", "mp4_h265", "mp4_mute", "3gp")) View.VISIBLE else View.GONE
        gGif.visibility = if (convKey == "gif") View.VISIBLE else View.GONE
        gM4a.visibility = if (convKey in setOf("m4a", "aac", "opus")) View.VISIBLE else View.GONE
        updateSummary()
    }

    private fun convVideoBitrate(s: SrcInfo, key: String): Int {
        val factor = listOf(1.0, 0.6, 0.35)[convVq] * (if (key == "mp4_h265") 0.65 else 1.0)
        return (maxOf(s.bitrate - 128_000L, 400_000L) * factor).toLong().coerceIn(200_000L, 30_000_000L).toInt()
    }

    private fun updateSummary() {
        val s = src ?: return
        val durMs = endMs - startMs
        val durS = durMs / 1000f
        val taskLabel = when (activeTool) {
            "trim" -> tr("قص الفيديو")
            "compress" -> tr("ضغط الفيديو")
            "convert" -> tr("تحويل الصيغة")
            else -> tr("تحسين الفيديو")
        }
        val sb = StringBuilder("${L("المهمة", "Task")}: $taskLabel\n")
        when (activeTool) {
            "trim" -> {
                sb.append("${L("المدة", "Duration")}: ${fmtTimeP(durMs)}\n")
                val t = muxTargetFor(srcExt, s.hasVideo)
                if (t != null) {
                    val est = if (s.durMs > 0) s.sizeBytes * durMs / s.durMs else 0L
                    sb.append(L("الناتج: نفس الصيغة (.${t.ext}) وبنفس الجودة ≈ ${fmtSize(est)}", "Output: same format (.${t.ext}) and same quality ≈ ${fmtSize(est)}"))
                } else {
                    sb.append(L("صيغة هذا الملف (.${srcExt.ifEmpty { "؟" }}) لا يمكن قصها مباشرة على الجهاز، سيُحفظ المقطع بصيغة ${if (s.hasVideo) "MP4" else "M4A"}.", "This file's format (.${srcExt.ifEmpty { "?" }}) can't be trimmed directly on this device; the clip will be saved as ${if (s.hasVideo) "MP4" else "M4A"}."))
                }
            }
            "convert" -> {
                val label = (vFormats + aFormats).firstOrNull { it.first == convKey }?.second ?: convKey
                sb.append(L("التحويل إلى: $label\n", "Convert to: $label\n"))
                when (convKey) {
                    "gif" -> sb.append(L("المدة: ${fmtTimeP(minOf(durMs, GIF_MAX_SECONDS * 1000L))} (الحد الأقصى $GIF_MAX_SECONDS ثانية) • 10 إطارات/ثانية", "Duration: ${fmtTimeP(minOf(durMs, GIF_MAX_SECONDS * 1000L))} (max $GIF_MAX_SECONDS s) • 10 fps"))
                    "wav" -> sb.append(L("غير مضغوط ≈ ${fmtSize(176_400L * s.durMs / 1000)}", "Uncompressed ≈ ${fmtSize(176_400L * s.durMs / 1000)}"))
                    "aiff" -> sb.append(L("غير مضغوط ≈ ${fmtSize(176_400L * s.durMs / 1000)}", "Uncompressed ≈ ${fmtSize(176_400L * s.durMs / 1000)}"))
                    "m4a", "aac", "opus" -> sb.append(L("≈ ${fmtSize(audioKbps * 125L * s.durMs / 1000)} عند $audioKbps kbps", "≈ ${fmtSize(audioKbps * 125L * s.durMs / 1000)} at $audioKbps kbps"))
                    else -> {
                        val vb = convVideoBitrate(s, convKey)
                        sb.append(L("≈ ${fmtSize((vb + 96_000L) * s.durMs / 8000L)} • بنفس الأبعاد الأصلية", "≈ ${fmtSize((vb + 96_000L) * s.durMs / 8000L)} • same dimensions as the original"))
                    }
                }
            }
            else -> {
                sb.append("${L("المدة", "Duration")}: ${fmtTimeP(durMs)}\n")
                if (!s.hasVideo) {
                    sb.append(tr("ملف صوتي: سيُحفظ بصيغة M4A"))
                } else {
                    val p = currentPlan()
                    val (ow, oh) = outSize(s)
                    val fw = if (p.th > 0) ((ow.toLong() * p.th / oh).toInt() and 1.inv()) else ow
                    val fh = if (p.th > 0) p.th else oh
                    val est = ((p.vb + 96_000L) * durS / 8f).toLong()
                    sb.append("${L("الناتج", "Output")}: ${fw}x$fh • ${p.vb / 1000} kbps • ${if (hevc) "H.265" else "H.264"} • ≈ ${fmtSize(est)}")
                    if (p.note.isNotEmpty()) sb.append("\n${p.note}")
                    if (s.bitrate in 1..1_200_000 && planMode == 0 && activeTool == "compress") sb.append(tr("\nالفيديو مضغوط أصلاً، لن يتغير حجمه كثيراً."))
                }
            }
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
            toast(tr("اسمح بالتخزين ثم اضغط ابدأ مرة ثانية"))
            return
        }
        cancelled = false
        pendingNote = ""
        when (activeTool) {
            "trim" -> startTrim()
            "convert" -> startConvert()
            else -> if (s.hasVideo) exportVideo() else exportM4a(audioKbps)
        }
    }

    // ---- Trim: same format, no re-encode
    private fun startTrim() {
        val s = src ?: return
        val u = uri ?: return
        setBusy(true)
        status(tr("جاري القص بنفس الصيغة والجودة..."))
        val ext = srcExt
        Thread {
            val target = muxTargetFor(ext, s.hasVideo)
            if (target != null) {
                val out = File(cacheDir, "vt_${System.nanoTime()}.${target.ext}")
                tempOut = out
                val ok = muxCopy(this, u, startMs * 1000L, endMs * 1000L, out, target,
                    { p -> ui.post { progress.progress = (p * 100).toInt() } }, { cancelled })
                if (cancelled) { out.delete(); return@Thread }
                if (ok) { finishOk(out, target.ext, target.mime, if (s.hasVideo) 0 else 1); return@Thread }
                out.delete()
            }
            if (ext == "wav" && !s.hasVideo) {
                val out = File(cacheDir, "vt_${System.nanoTime()}.wav")
                tempOut = out
                val ok = decodeToWav(this, u, startMs * 1000L, endMs * 1000L, out,
                    { p -> ui.post { progress.progress = (p * 100).toInt() } }, { cancelled })
                if (cancelled) { out.delete(); return@Thread }
                if (ok) { finishOk(out, "wav", "audio/x-wav", 1); return@Thread }
                out.delete()
            }
            ui.post { if (!cancelled) trimReencode() }
        }.start()
    }

    /** Last resort when the container cannot be cut directly: precise cut, saved as MP4 / M4A. */
    private fun trimReencode() {
        val s = src ?: return
        val u = uri ?: return
        pendingNote = L("تعذر القص بنفس الصيغة الأصلية فتم الحفظ بصيغة ${if (s.hasVideo) "MP4" else "M4A"}", "Couldn't trim in the original format, so it was saved as ${if (s.hasVideo) "MP4" else "M4A"}")
        if (!s.hasVideo) { exportM4a(192); return }
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip()).build()
        val vb = maxOf(s.bitrate - 128_000L, 500_000L).coerceAtMost(30_000_000L).toInt()
        val tb = Transformer.Builder(this).setEncoderFactory(
            DefaultEncoderFactory.Builder(this)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(vb).build())
                .setEnableFallback(true)
                .build()
        )
        runTransformer(tb, EditedMediaItem.Builder(item).build(), "mp4", "video/mp4", 0, null)
    }

    // ---- Convert
    private fun startConvert() {
        val s = src ?: return
        when (convKey) {
            "mp4_h264", "mp4_h265", "mp4_mute", "3gp" -> convertVideo(s)
            "gif" -> convertGif(s)
            "m4a" -> exportM4a(audioKbps)
            "aac" -> exportAac()
            "wav" -> exportWav()
            "aiff", "opus" -> exportViaWav(convKey)
        }
    }

    private fun convertVideo(s: SrcInfo) {
        val u = uri ?: return
        if (!s.hasVideo) { toast(tr("هذا الملف صوتي فقط")); return }
        val hevcOut = convKey == "mp4_h265"
        val vb = convVideoBitrate(s, convKey)
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(u))
            .setRemoveAudio(convKey == "mp4_mute")
            .build()
        val tb = Transformer.Builder(this)
            .setVideoMimeType(if (hevcOut) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(this)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(vb).build())
                    .setEnableFallback(true)
                    .build()
            )
        if (convKey == "3gp" && Build.VERSION.SDK_INT >= 26) {
            runTransformer(tb, edited, "mp4", "video/mp4", 0, null) { mp4 ->
                status(tr("جاري التحويل إلى 3GP..."))
                Thread {
                    val out = File(cacheDir, "vt_${System.nanoTime()}.3gp")
                    tempExtra = out
                    val target = MuxTarget(MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP, "3gp", "video/3gpp")
                    val ok = muxCopy(this, Uri.fromFile(mp4), 0L, s.durMs * 1000L + 10_000_000L, out, target,
                        { }, { cancelled })
                    mp4.delete()
                    if (cancelled) { out.delete(); return@Thread }
                    if (!ok) { out.delete(); ui.post { fail(tr("تعذر إنشاء ملف 3GP على هذا الجهاز")) }; return@Thread }
                    tempExtra = null
                    finishOk(out, "3gp", "video/3gpp", 0)
                }.start()
            }
        } else {
            runTransformer(tb, edited, "mp4", "video/mp4", 0, null)
        }
    }

    private fun convertGif(s: SrcInfo) {
        val u = uri ?: return
        if (!s.hasVideo) { toast(tr("هذا الملف صوتي فقط")); return }
        val width = listOf(320, 480, 640)[gifIdx]
        setBusy(true)
        status(tr("جاري إنشاء GIF..."))
        Thread {
            val out = File(cacheDir, "vt_${System.nanoTime()}.gif")
            tempOut = out
            val ok = videoToGif(this, u, startMs * 1000L, endMs * 1000L, width, out,
                { p -> ui.post { progress.progress = (p * 100).toInt() } }, { cancelled })
            if (cancelled) { out.delete(); return@Thread }
            if (!ok) { out.delete(); ui.post { fail(tr("فشل إنشاء GIF")) }; return@Thread }
            finishOk(out, "gif", "image/gif", 2)
        }.start()
    }

    private fun exportAac() {
        val u = uri ?: return
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip()).build()
        val edited = EditedMediaItem.Builder(item).setRemoveVideo(true).build()
        val tb = Transformer.Builder(this)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(this)
                    .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(audioKbps * 1000).build())
                    .build()
            )
        runTransformer(tb, edited, "m4a", "audio/mp4", 1, null) { m4a ->
            Thread {
                val out = File(cacheDir, "vt_${System.nanoTime()}.aac")
                tempExtra = out
                val ok = m4aToAdts(m4a, out) { cancelled }
                m4a.delete()
                if (cancelled) { out.delete(); return@Thread }
                if (!ok) { out.delete(); ui.post { fail(tr("فشل التحويل إلى AAC")) }; return@Thread }
                tempExtra = null
                finishOk(out, "aac", "audio/aac", 1)
            }.start()
        }
    }

    /** AIFF / Opus: decode to a temporary WAV first, then encode it. */
    private fun exportViaWav(key: String) {
        val u = uri ?: return
        val ext = if (key == "opus") "ogg" else "aiff"
        val mime = if (key == "opus") "audio/ogg" else "audio/aiff"
        setBusy(true)
        status(tr("جاري التحويل..."))
        Thread {
            val wav = File(cacheDir, "vt_${System.nanoTime()}.wav")
            tempExtra = wav
            val ok1 = decodeToWav(this, u, startMs * 1000L, endMs * 1000L, wav,
                { p -> ui.post { progress.progress = (p * 50).toInt() } }, { cancelled })
            if (cancelled) { wav.delete(); return@Thread }
            if (!ok1) { wav.delete(); ui.post { fail(tr("فشل التحويل: الصيغة غير مدعومة على هذا الجهاز")) }; return@Thread }
            val out = File(cacheDir, "vt_${System.nanoTime()}.$ext")
            tempOut = out
            val prog = { p: Float -> ui.post { progress.progress = 50 + (p * 50).toInt() }; Unit }
            val ok2 = if (key == "opus") wavToOpus(wav, out, audioKbps, prog) { cancelled }
                      else wavToAiff(wav, out, prog) { cancelled }
            wav.delete()
            tempExtra = null
            if (cancelled) { out.delete(); return@Thread }
            if (!ok2) { out.delete(); ui.post { fail(tr("فشل التحويل: هذه الصيغة غير مدعومة على جهازك")) }; return@Thread }
            finishOk(out, ext, mime, 1)
        }.start()
    }

    private fun clip(): MediaItem.ClippingConfiguration =
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()

    private fun exportVideo() {
        val s = src ?: return
        val u = uri ?: return
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip()).build()
        val vEffects = mutableListOf<Effect>()
        val aProcs = mutableListOf<AudioProcessor>()
        val tb = Transformer.Builder(this)

        run {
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
        runTransformer(tb, edited, "mp4", "video/mp4", 0, null)
    }

    private fun exportM4a(kbps: Int) {
        val u = uri ?: return
        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(clip()).build()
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
                    .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(kbps * 1000).build())
                    .build()
            )
        runTransformer(tb, edited, "m4a", "audio/mp4", 1, null)
    }

    private fun exportWav() {
        val u = uri ?: return
        val s = startMs * 1000L
        val e = endMs * 1000L
        setBusy(true)
        status(tr("جاري التحويل إلى WAV..."))
        Thread {
            val out = File(cacheDir, "vt_${System.nanoTime()}.wav")
            tempOut = out
            val ok = decodeToWav(this, u, s, e, out, { p -> ui.post { progress.progress = (p * 100).toInt() } }, { cancelled })
            if (cancelled) { out.delete(); return@Thread }
            if (!ok) {
                out.delete()
                ui.post { fail(tr("فشل التحويل: الصيغة غير مدعومة على هذا الجهاز")) }
                return@Thread
            }
            finishOk(out, "wav", "audio/x-wav", 1)
        }.start()
    }

    private fun runTransformer(
        tb: Transformer.Builder,
        edited: EditedMediaItem,
        ext: String,
        mime: String,
        kind: Int,
        fallback: (() -> Unit)?,
        afterwards: ((File) -> Unit)? = null,
    ) {
        val out = File(cacheDir, "vt_${System.nanoTime()}.$ext")
        tempOut = out
        val t = tb.addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (afterwards != null) afterwards(out) else finishOk(out, ext, mime, kind)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                out.delete()
                if (cancelled) return
                if (fallback != null) {
                    status(tr("القص السريع غير مدعوم لهذا الملف، جاري المعالجة العادية..."))
                    ui.post { fallback() }
                } else {
                    fail("${tr("فشل")}: ${exportException.errorCodeName}\n${exportException.message}")
                }
            }
        }).build()
        transformer = t
        setBusy(true)
        status(tr("جاري المعالجة..."))
        try {
            t.start(edited, out.absolutePath)
        } catch (e: Exception) {
            fail(L("تعذر البدء: ${e.message}", "Couldn't start: ${e.message}"))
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

    private fun finishOk(out: File, ext: String, mime: String, kind: Int) {
        ui.post { status(tr("جاري الحفظ في المعرض...")) }
        val customName = nameInput.text?.toString()
        Thread {
            val ok = try { saveOutput(this, out, mime, kind, ext, customName) } catch (e: Exception) { false }
            val size = out.length()
            out.delete()
            val orig = src?.sizeBytes ?: 0L
            ui.post {
                transformer = null
                setBusy(false)
                val folder = when (kind) { 0 -> "Movies/VideoTool"; 1 -> "Music/VideoTool"; else -> "Pictures/VideoTool" }
                val note = if (pendingNote.isNotEmpty()) "\n$pendingNote" else ""
                pendingNote = ""
                status(
                    if (ok) L("تم الحفظ ✓ ($folder)\nالأصلي ${fmtSize(orig)} ← الناتج ${fmtSize(size)}$note", "Saved ✓ ($folder)\nOriginal ${fmtSize(orig)} → Output ${fmtSize(size)}$note")
                    else tr("فشل الحفظ في المعرض")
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
        tempExtra?.delete()
        setBusy(false)
        status(tr("تم الإلغاء"))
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

    // ------------------------------------------------------------------ first-run neon language picker
    private var langChooser: View? = null
    private val neonAnims = mutableListOf<android.animation.ValueAnimator>()

    private fun stopNeon() {
        neonAnims.forEach { it.cancel() }
        neonAnims.clear()
    }

    private fun chooseLanguage(code: String) {
        stopNeon()
        prefs.edit().putString("lang", code).putBoolean("lang_chosen", true).apply()
        recreate() // attachBaseContext applies the language and RTL/LTR
    }

    private fun neonCard(flag: String, name: String, sub: String, color: Int, code: String, delay: Long): View {
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        val frame = FrameLayout(this)
        val glow = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.argb(26, r, g, b))
                setStroke(dp(7), Color.argb(80, r, g, b))
            }
        }
        frame.addView(glow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val card = vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.rgb(9, 11, 26))
                setStroke(dp(2), color)
            }
            setPadding(dp(10), dp(20), dp(10), dp(18))
            isClickable = true
            isFocusable = true
            setOnClickListener { chooseLanguage(code) }
        }
        card.addView(TextView(this).apply { text = flag; textSize = 46f; gravity = Gravity.CENTER })
        card.addView(TextView(this).apply {
            text = name
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setShadowLayer(dp(10).toFloat(), 0f, 0f, color)
            setPadding(0, dp(8), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = sub
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(color)
            setShadowLayer(dp(6).toFloat(), 0f, 0f, color)
        })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(7), dp(7), dp(7), dp(7))
        frame.addView(card, lp)
        // pulsing glow
        neonAnims.add(android.animation.ValueAnimator.ofFloat(0.25f, 1f).apply {
            duration = 1300
            startDelay = delay
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            addUpdateListener { glow.alpha = it.animatedValue as Float }
            start()
        })
        return frame
    }

    private fun showLanguageChooser() {
        val cyan = Color.rgb(0, 238, 255)
        val magenta = Color.rgb(255, 46, 205)
        val content = findViewById<FrameLayout>(android.R.id.content)
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true // swallow touches
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(3, 4, 14), Color.rgb(15, 5, 34)))
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val title = TextView(this).apply {
            text = "VIDEOTOOL"
            textSize = 34f
            letterSpacing = 0.18f
            gravity = Gravity.CENTER
            setTextColor(cyan)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(dp(14).toFloat(), 0f, 0f, cyan)
        }
        overlay.addView(title)
        // title slowly cycles cyan <-> magenta
        neonAnims.add(android.animation.ValueAnimator.ofObject(android.animation.ArgbEvaluator(), cyan, magenta).apply {
            duration = 2600
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            addUpdateListener {
                val c = it.animatedValue as Int
                title.setTextColor(c)
                title.setShadowLayer(dp(14).toFloat(), 0f, 0f, c)
            }
            start()
        })
        overlay.addView(TextView(this).apply {
            text = "by LIGHTOO"
            textSize = 12f
            letterSpacing = 0.3f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(170, 255, 255, 255))
            setPadding(0, dp(4), 0, dp(34))
        })
        overlay.addView(TextView(this).apply {
            text = "اختر لغتك  •  Choose your language"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(20))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(neonCard("\uD83C\uDDEE\uD83C\uDDF6", "العربية", "Arabic • Iraq", cyan, "ar", 0),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(neonCard("\uD83C\uDDFA\uD83C\uDDF8", "English", "United States", magenta, "en", 650),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        overlay.addView(row)
        overlay.addView(TextView(this).apply {
            text = "يمكنك تغييرها لاحقاً من الإعدادات  •  You can change it later in Settings"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(140, 255, 255, 255))
            setPadding(0, dp(26), 0, 0)
        })
        content.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        langChooser = overlay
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
}
