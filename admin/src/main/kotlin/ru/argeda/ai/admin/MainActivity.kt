package ru.argeda.ai.admin

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * ARGEDA Админ — открывает админку сайта ai.argeda.ru (/admin).
 * Вход обычный, через форму сайта: в приложении нет ни паролей, ни ключей.
 * Адрес: пока домен ai.argeda.ru не переведён на новый сервер, приложение само
 * уходит на прямой адрес 185.225.35.50; после перевода — на https://ai.argeda.ru.
 */
class MainActivity : Activity() {

    companion object {
        private const val DOMEN = "https://ai.argeda.ru"
        private const val IP = "http://185.225.35.50"
        private val SVOI = setOf("ai.argeda.ru", "185.225.35.50")
        private const val VERSIYA_URL =
            "https://github.com/antennashopru-web/argeda-ai-android/releases/download/admin/versiya-admin.json"
        private const val RC_FILE = 1
        private const val PREFS = "admin"
        private const val K_ADRES = "adres" // avto | domen | ip
    }

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private var baza: String? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var obnovlenieProvereno = false
    private var posleVyhoda = false
    private var chistitIstoriyu = false

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val koren = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0C0E"))
        }
        koren.addView(sdelatPanel())
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        koren.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        status = TextView(this).apply {
            setTextColor(Color.parseColor("#9AA0AD"))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
            text = "Подключаюсь к сайту…"
        }
        koren.addView(status, LinearLayout.LayoutParams(-1, -2))
        web = WebView(this)
        web.visibility = View.GONE
        koren.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(koren)

        // Android 15 рисует под системными полосами — отступаем сами.
        koren.setOnApplyWindowInsetsListener { v, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val s = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(s.left, s.top, s.right, s.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            }
            ins
        }

        nastroitWeb()
        if (savedInstanceState != null && web.restoreState(savedInstanceState) != null) {
            baza = savedInstanceState.getString("baza")
            web.visibility = View.VISIBLE
            status.visibility = View.GONE
        } else {
            podklyuchitsya("/admin")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        outState.putString("baza", baza)
    }

    // ---------- верхняя панель ----------

    private fun sdelatPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0B2352"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val knopki = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        knopki.addView(knopka("Сводка") { otkryt("/admin") })
        knopki.addView(knopka("Жалобы") { otkryt("/admin/zhaloby") })
        knopki.addView(knopka("Галерея") { otkryt("/admin/galereya") })
        knopki.addView(knopka("Сайт") { otkryt("/") })
        val skroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(knopki)
        }
        panel.addView(skroll, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(knopka("⟳", krug = true) { obnovit() })
        panel.addView(knopka("⋮", krug = true) { menyu() })
        return panel
    }

    private fun knopka(tekst: String, krug: Boolean = false, deystvie: () -> Unit): TextView =
        TextView(this).apply {
            text = tekst
            textSize = if (krug) 18f else 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(if (krug) 40 else 0)
            minHeight = dp(36)
            setPadding(dp(if (krug) 8 else 14), dp(6), dp(if (krug) 8 else 14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor(if (krug) "#00000000" else "#1C3A72"))
            }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
            setOnClickListener { deystvie() }
        }

    private fun menyu() {
        val rezhim = prefs.getString(K_ADRES, "avto")
        val punkty = arrayOf(
            (if (rezhim == "avto") "✓ " else "") + "Адрес сайта: сам выбирает",
            (if (rezhim == "domen") "✓ " else "") + "Адрес сайта: ai.argeda.ru",
            (if (rezhim == "ip") "✓ " else "") + "Адрес сайта: 185.225.35.50",
            "Войти другим аккаунтом",
            "Проверить обновление",
            "О приложении"
        )
        AlertDialog.Builder(this)
            .setTitle("ARGEDA Админ")
            .setItems(punkty) { _, i ->
                when (i) {
                    0, 1, 2 -> {
                        prefs.edit().putString(K_ADRES, arrayOf("avto", "domen", "ip")[i]).apply()
                        podklyuchitsya(tekushchiyPut() ?: "/admin")
                    }
                    3 -> { posleVyhoda = true; otkryt("/vyhod") }
                    4 -> proveritObnovlenie(sam = true)
                    5 -> AlertDialog.Builder(this)
                        .setTitle("ARGEDA Админ ${versiya()}")
                        .setMessage("Админка сайта ai.argeda.ru.\nСейчас открыт: ${baza ?: "—"}\n\nВход — обычным аккаунтом админа сайта.")
                        .setPositiveButton("Понятно", null)
                        .show()
                }
            }
            .show()
    }

    // ---------- адрес сайта ----------

    /** Отвечает ли по этому адресу НОВЫЙ сайт (у него есть /api/zdorove с полем baza). */
    private fun zhivoy(adres: String): Boolean = try {
        val c = URL("$adres/api/zdorove").openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.instanceFollowRedirects = false
        val kod = c.responseCode
        val telo = if (kod in 200..299) c.inputStream.bufferedReader().use { it.readText() } else ""
        c.disconnect()
        kod in 200..299 && JSONObject(telo).has("baza")
    } catch (_: Exception) {
        false
    }

    private fun podklyuchitsya(put: String) {
        web.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = "Подключаюсь к сайту…"
        val rezhim = prefs.getString(K_ADRES, "avto")
        Thread {
            val adres = when (rezhim) {
                "domen" -> DOMEN
                "ip" -> IP
                else -> when {
                    zhivoy(DOMEN) -> DOMEN
                    zhivoy(IP) -> IP
                    else -> null
                }
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (adres == null) {
                    pokazatOshibku("Сайт не отвечает ни по ai.argeda.ru, ни по 185.225.35.50.\nПроверьте интернет и нажмите ⟳.")
                } else {
                    baza = adres
                    web.visibility = View.VISIBLE
                    status.visibility = View.GONE
                    web.loadUrl(adres + put)
                }
            }
            if (!obnovlenieProvereno) {
                obnovlenieProvereno = true
                proveritObnovlenie(sam = false)
            }
        }.start()
    }

    private fun otkryt(put: String) {
        val b = baza
        if (b == null) podklyuchitsya(put) else {
            web.visibility = View.VISIBLE
            status.visibility = View.GONE
            web.loadUrl(b + put)
        }
    }

    private fun obnovit() {
        if (baza == null || web.visibility != View.VISIBLE) podklyuchitsya(tekushchiyPut() ?: "/admin") else web.reload()
    }

    private fun tekushchiyPut(): String? {
        val u = web.url?.let { Uri.parse(it) } ?: return null
        if (u.host !in SVOI) return null
        return (u.encodedPath ?: "/") + (u.encodedQuery?.let { "?$it" } ?: "")
    }

    private fun pokazatOshibku(tekst: String) {
        web.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = tekst
    }

    // ---------- WebView ----------

    private fun nastroitWeb() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = "$userAgentString ArgedaAdmin/${versiya()}"
        }
        web.setBackgroundColor(Color.parseColor("#0B0C0E"))

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if ((u.scheme == "http" || u.scheme == "https") && u.host in SVOI) return false
                otkrytSnaruzhi(u)
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                CookieManager.getInstance().flush()
                val b = baza
                if (posleVyhoda && b != null) {
                    posleVyhoda = false
                    chistitIstoriyu = true
                    view.loadUrl("$b/vhod?dalee=" + Uri.encode("/admin"))
                    return
                }
                // После ухода на вход «назад» не должен возвращать на пустую админку.
                if (chistitIstoriyu && url?.contains("/vhod") == true) {
                    chistitIstoriyu = false
                    view.clearHistory()
                }
                // Вошли не админом — сайт уводит в кабинет. Подскажем.
                val p = url?.let { Uri.parse(it).path } ?: ""
                if (p.startsWith("/kabinet") && view.copyBackForwardList().let { l ->
                        (0 until l.size).any { Uri.parse(l.getItemAtIndex(it).url).path?.startsWith("/admin") == true }
                    }) {
                    Toast.makeText(this@MainActivity, "Этот аккаунт не админ. Меню ⋮ → «Войти другим аккаунтом».", Toast.LENGTH_LONG).show()
                }
            }

            override fun onReceivedHttpError(view: WebView, req: WebResourceRequest, resp: WebResourceResponse) {
                if (!req.isForMainFrame) return
                val put = req.url.path ?: ""
                // Админка отвечает «не найдено», пока не вошли админом — ведём на вход и обратно.
                if (resp.statusCode == 404 && put.startsWith("/admin")) {
                    val b = baza ?: return
                    Toast.makeText(this@MainActivity, "Войдите аккаунтом админа", Toast.LENGTH_SHORT).show()
                    chistitIstoriyu = true
                    view.loadUrl("$b/vhod?dalee=" + Uri.encode(put))
                }
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (!req.isForMainFrame) return
                progress.visibility = View.GONE
                pokazatOshibku("Нет связи с сайтом (${err.description}).\nНажмите ⟳, чтобы попробовать снова.")
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                progress.progress = p
            }

            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(params.createIntent(), RC_FILE)
                    true
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }

        web.setDownloadListener { url, ua, cd, mime, _ ->
            try {
                val imya = URLUtil.guessFileName(url, cd, mime)
                val r = DownloadManager.Request(Uri.parse(url))
                    .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                    .addRequestHeader("User-Agent", ua)
                    .setMimeType(mime)
                    .setTitle(imya)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, imya)
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
                Toast.makeText(this, "Скачиваю: $imya", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                otkrytSnaruzhi(Uri.parse(url))
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RC_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    private fun otkrytSnaruzhi(u: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, u))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Нечем открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.visibility == View.VISIBLE && web.canGoBack()) web.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---------- обновление ----------

    private fun versiya(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    @Suppress("DEPRECATION")
    private fun kodVersii(): Long = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (_: Exception) {
        0
    }

    /** Новая версия лежит в Releases репозитория (выпуск с меткой admin). */
    private fun proveritObnovlenie(sam: Boolean) {
        Thread {
            val j = try {
                val c = URL(VERSIYA_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val t = if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
                c.disconnect()
                t?.let { JSONObject(it) }
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val kod = j?.optLong("versionCode", 0) ?: 0
                if (j != null && kod > kodVersii()) {
                    AlertDialog.Builder(this)
                        .setTitle("Есть новая версия ${j.optString("versionName")}")
                        .setMessage(j.optString("chto").ifBlank { "Обновление приложения ARGEDA Админ." })
                        .setPositiveButton("Скачать") { _, _ -> otkrytSnaruzhi(Uri.parse(j.optString("url"))) }
                        .setNegativeButton("Позже", null)
                        .show()
                } else if (sam) {
                    Toast.makeText(this, if (j == null) "Не удалось проверить обновление" else "Стоит последняя версия ${versiya()}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
