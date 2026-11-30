package com.videotool

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Mandatory in-app updater (GitHub Releases).
 *
 * Gate rules:
 *  - When a newer versionCode exists the dialog cannot be dismissed: the only exits are
 *    "install" or "exit app".
 *  - Returning from Android's installer / unknown-sources screen without installing keeps
 *    the gate active, without stacking a second dialog.
 *  - A finished download is reused instead of downloaded again.
 */
class Updater(
    private val act: Activity,
    private val ui: Handler,
    private val dp: (Int) -> Int,
    private val ink: () -> Int,
    private val muted: () -> Int,
    private val onClear: () -> Unit,
    private val toast: (String) -> Unit,
) {
    private var requiredUrl: String? = null
    private var dialog: AlertDialog? = null
    private var progress: ProgressBar? = null
    private var statusView: TextView? = null
    private var installButton: Button? = null
    private var downloadedUri: Uri? = null
    private var pendingInstall: Uri? = null
    private var downloading = false

    val isRequired: Boolean get() = requiredUrl != null

    fun check() {
        Thread {
            try {
                val conn = java.net.URL("https://api.github.com/repos/Lightoo00/VideoTool/releases/latest")
                    .openConnection() as java.net.HttpURLConnection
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
                    val a = assets.getJSONObject(i)
                    // Filename produced by .github/workflows/build.yml
                    if (a.optString("name").equals("VideoTool-release.apk", true)) {
                        apkUrl = a.optString("browser_download_url")
                        break
                    }
                }
                @Suppress("DEPRECATION")
                val localCode = act.packageManager.getPackageInfo(act.packageName, 0).versionCode.toLong()
                val remoteCode = Regex("""versionCode\s*:\s*(\d+)""")
                    .find(release.optString("body"))?.groupValues?.get(1)?.toLongOrNull()
                ui.post {
                    if (remoteCode != null && remoteCode > localCode) {
                        if (apkUrl.isNullOrBlank()) {
                            onClear()
                            toast(tr("يوجد تحديث جديد، لكن ملف APK غير موجود في إصدار GitHub الأخير."))
                        } else {
                            requiredUrl = apkUrl
                            showDialog()
                        }
                    } else {
                        onClear()
                    }
                }
            } catch (_: Exception) {
                // GitHub unreachable: allow offline use.
                ui.post {
                    onClear()
                    toast(tr("تعذر فحص التحديثات الآن. يمكنك المحاولة عند توفر الإنترنت."))
                }
            }
        }.start()
    }

    /** Call from Activity.onResume. */
    fun onResume() {
        pendingInstall?.let { uri ->
            if (Build.VERSION.SDK_INT < 26 || act.packageManager.canRequestPackageInstalls()) {
                pendingInstall = null
                launchInstaller(uri)
                return
            }
        }
        if (isRequired) showDialog()   // no-op while the dialog is already visible
    }

    private fun showDialog() {
        if (act.isFinishing || dialog?.isShowing == true) return
        val panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
        }
        panel.addView(TextView(act).apply {
            text = tr("يتوفر تحديث جديد من LIGHTOO، وهو مطلوب لمتابعة استخدام VideoTool.")
            textSize = 15f
            setTextColor(ink())
        })
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = if (downloadedUri != null) 100 else 0
        }
        progress = bar
        panel.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(12)).apply { topMargin = dp(18) })
        val statusTv = TextView(act).apply {
            text = if (downloadedUri != null) tr("اكتمل تحميل التحديث. اضغط تثبيت للمتابعة.") else tr("جاهز لبدء التنزيل")
            textSize = 13f
            setTextColor(muted())
            setPadding(0, dp(10), 0, dp(8))
        }
        statusView = statusTv
        panel.addView(statusTv)
        val installBtn = Button(act).apply {
            text = tr("تثبيت التحديث")
            isAllCaps = false
            visibility = if (downloadedUri != null) View.VISIBLE else View.GONE
            setOnClickListener { install() }
        }
        installButton = installBtn
        panel.addView(installBtn)

        val d = AlertDialog.Builder(act)
            .setTitle(tr("تحديث VideoTool"))
            .setView(panel)
            .setCancelable(false)
            .setNegativeButton(tr("خروج"), null)
            .setPositiveButton(tr("بدء التحميل"), null)
            .create()
        d.setCanceledOnTouchOutside(false)
        d.setOnShowListener {
            val pos = d.getButton(AlertDialog.BUTTON_POSITIVE)
            if (downloadedUri != null) pos.visibility = View.GONE
            pos.setOnClickListener {
                if (!downloading) {
                    pos.isEnabled = false
                    download()
                }
            }
            // Mandatory update: leaving means closing the app, never using the old version.
            d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { act.finishAffinity() }
        }
        dialog = d
        d.show()
    }

    private fun install() {
        val uri = downloadedUri ?: return
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            pendingInstall = uri
            act.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))
            )
        } else {
            pendingInstall = null
            launchInstaller(uri)
        }
    }

    private fun download() {
        val url = requiredUrl ?: return
        downloading = true
        statusView?.text = tr("جارٍ الاتصال بخادم التحديث...")
        Thread {
            var conn: java.net.HttpURLConnection? = null
            try {
                conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "VideoTool-Lightoo-Android")
                }
                conn.connect()
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                val apk = File(act.cacheDir, "videotool-update.apk")
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(apk).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastPct = -2
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
                            // Post only when the visible value changes.
                            if (pct != lastPct || pct < 0) {
                                lastPct = pct
                                val kb = done / 1024
                                ui.post {
                                    progress?.isIndeterminate = pct < 0
                                    if (pct >= 0) progress?.progress = pct
                                    statusView?.text = if (pct >= 0) L("جارٍ تحميل الإصدار الجديد... $pct%", "Downloading the new version... $pct%")
                                    else L("جارٍ تحميل الإصدار الجديد... $kb KB", "Downloading the new version... $kb KB")
                                }
                            }
                        }
                        output.flush()
                    }
                }
                if (!apk.exists() || apk.length() < 1024) throw IllegalStateException(tr("ملف التحديث غير مكتمل"))
                @Suppress("DEPRECATION")
                val info = act.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                if (info == null || info.packageName != act.packageName) {
                    apk.delete()
                    throw IllegalStateException(tr("ملف التحديث تالف أو لا يخص التطبيق"))
                }
                val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", apk)
                ui.post {
                    downloadedUri = uri
                    downloading = false
                    progress?.isIndeterminate = false
                    progress?.progress = 100
                    statusView?.text = tr("اكتمل تحميل التحديث. اضغط تثبيت للمتابعة.")
                    installButton?.visibility = View.VISIBLE
                    dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.visibility = View.GONE
                }
            } catch (e: Exception) {
                ui.post {
                    downloading = false
                    progress?.isIndeterminate = false
                    progress?.progress = 0
                    statusView?.text = L("فشل تحميل التحديث: ${e.message ?: "خطأ غير معروف"}", "Update download failed: ${e.message ?: "unknown error"}")
                    dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                        text = tr("إعادة المحاولة")
                        isEnabled = true
                    }
                }
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    private fun launchInstaller(apkUri: Uri) {
        try {
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            act.startActivity(i)
        } catch (e: Exception) {
            toast(L("تعذر فتح مثبت التحديث: ${e.message}", "Couldn't open the update installer: ${e.message}"))
        }
    }
}
