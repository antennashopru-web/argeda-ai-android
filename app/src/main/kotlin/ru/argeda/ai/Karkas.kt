package ru.argeda.ai

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Offline shell: the app's own screen (assets/karkas/index.html) shown when the site does not answer.
 * It keeps working without the internet: sections, files saved from the site, snapshots of recently opened pages.
 */
class Karkas(private val a: MainActivity, val view: WebView) {
    companion object {
        const val HOST = "ai.argeda.ru"
        private const val MAX_FILES = 300
        private const val MAX_PAGES = 12
        private val NE_SOHRANYAT = arrayOf("/api", "/vhod", "/oplata", "/registratsiya", "/vyhod", "/admin")

        fun estSet(c: Context): Boolean = try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
            cm == null || cm.activeNetwork != null
        } catch (e: Exception) { true }

        /** A file saved without a proper type (CDN answers "application/octet-stream"): guess it by the name. */
        fun tipPoImeni(mime: String?, name: String?): String {
            val m = mime?.lowercase() ?: ""
            if (m.isNotEmpty() && m != "application/octet-stream" && m != "binary/octet-stream") return mime!!
            val ext = (name ?: "").substringBefore('?').substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "heic" -> "image/heic"
                "mp4", "m4v" -> "video/mp4"; "mov" -> "video/quicktime"; "webm" -> "video/webm"
                "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "m4a" -> "audio/mp4"; "ogg" -> "audio/ogg"; "flac" -> "audio/flac"
                "pdf" -> "application/pdf"; "txt" -> "text/plain"; "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "doc" -> "application/msword"; "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"; "zip" -> "application/zip"
                else -> mime ?: ""
            }
        }

        private fun imya(path: String): String {
            val s = path.replace(Regex("[^A-Za-z0-9_-]+"), "_").replace(Regex("^_+|_+$"), "")
            return if (s.isEmpty()) "glavnaya" else if (s.length > 80) s.substring(0, 80) else s
        }
    }

    private val prefs: SharedPreferences = a.getSharedPreferences("karkas", Context.MODE_PRIVATE)
    private val dir = File(a.filesDir, "stranitsy").apply { mkdirs() }
    private val h = Handler(Looper.getMainLooper())
    private var snimokZadacha: Runnable? = null
    private var zagruzhen = false
    @Volatile private var sost = "proverka"

    /** The shell's own music player owns the notification (not the site's). */
    @Volatile var pleerNash = false

    /** Held open on purpose (text shared into the app): the user picks a section first, even if the site is up. */
    var zakrep = false
    @Volatile private var startEkran: String? = null

    init {
        val s = view.settings
        s.javaScriptEnabled = true
        s.allowFileAccess = false          // assets are still readable; nothing else on disk
        s.allowContentAccess = true        // thumbnails of saved files (content://)
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false  // muted example clips loop on their own
        view.setBackgroundColor(0xFF0B0C0E.toInt())
        view.addJavascriptInterface(Most(), "ArgedaKarkas")
        // pictures of works stored on the site load with the person's sign-in
        try { CookieManager.getInstance().setAcceptThirdPartyCookies(view, true) } catch (ignored: Exception) {}
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(w: WebView, r: WebResourceRequest): Boolean = true
        }
    }

    fun vidim(): Boolean = view.visibility == View.VISIBLE

    /** Show the shell. sostoyanie: "net" — no connection, "proverka" — checking. */
    fun pokazat(sostoyanie: String) {
        sost = sostoyanie
        if (!zagruzhen) { view.loadUrl("file:///android_asset/karkas/index.html"); zagruzhen = true }
        else js("window.karkasObnovit&&window.karkasObnovit(" + JSONObject.quote(sostoyanie) + ")")
        view.visibility = View.VISIBLE
    }

    fun igraet(): Boolean = pleerNash && PleerService.playing

    fun skryt() {
        if (zakrep || igraet()) { sost = "ok"; js("window.karkasObnovit&&window.karkasObnovit('ok')"); return }
        view.visibility = View.GONE
    }

    fun skrytVsegda() { zakrep = false; view.visibility = View.GONE }

    /** Open one of the shell's own screens: glavnaya, sozdat, razdel (k), fayly, kabinet; text — prefill. */
    fun ekran(name: String?, k: String?, text: String?) {
        val e = try {
            JSONObject().put("n", name).put("k", k ?: "").put("t", text ?: "").toString()
        } catch (ex: Exception) { return }
        startEkran = e
        if (zagruzhen) js("window.karkasEkran&&window.karkasEkran($e)")
    }

    /** The site failed again while the shell is open: tell the page so the button comes back. */
    fun neUdalos() { sost = "net"; if (vidim()) js("window.karkasObnovit&&window.karkasObnovit('net')") }

    private fun js(s: String) { view.post { view.evaluateJavascript(s, null) } }

    // ---------- saved files journal ----------

    fun zapisatFayl(u: Uri?, mime: String?, name: String?) {
        if (u == null) return
        try {
            val old = JSONArray(prefs.getString("fayly", "[]")); val nov = JSONArray()
            val f = JSONObject().put("uri", u.toString()).put("mime", tipPoImeni(mime, name))
                .put("name", name ?: "fayl").put("t", System.currentTimeMillis())
            nov.put(f)
            var i = 0
            while (i < old.length() && nov.length() < MAX_FILES) {
                if (u.toString() != old.getJSONObject(i).optString("uri")) nov.put(old.getJSONObject(i))
                i++
            }
            prefs.edit().putString("fayly", nov.toString()).apply()
        } catch (ignored: Exception) {}
    }

    // ---------- tasks prepared without the server ----------

    fun zadaniya(): JSONArray = try { JSONArray(prefs.getString("zadaniya", "[]")) } catch (e: Exception) { JSONArray() }
    fun sohranitZadaniya(z: JSONArray) { prefs.edit().putString("zadaniya", z.toString()).apply() }
    fun vzyatZadanie(i: Int): JSONObject? {
        val z = zadaniya(); val b = JSONArray(); var o: JSONObject? = null
        for (j in 0 until z.length()) { if (j == i) o = z.optJSONObject(j) else b.put(z.opt(j)) }
        sohranitZadaniya(b); return o
    }

    // ---------- page snapshots ----------

    /** Save a copy of the page a few seconds after it settles (so the content has rendered). */
    fun zaplanirovatSnimok(w: WebView, url: String?) {
        snimokZadacha?.let { h.removeCallbacks(it) }
        val u = if (url == null) null else Uri.parse(url)
        if (u == null || HOST != u.host || "https" != u.scheme) return
        val path = if (u.path.isNullOrEmpty()) "/" else u.path!!
        for (p in NE_SOHRANYAT) if (path.startsWith(p)) return
        val z = Runnable {
            if (w.url == null || w.url != url || w.progress < 100) return@Runnable
            val title = w.title ?: path
            val file = File(dir, imya(path) + ".mht").absolutePath
            try {
                w.saveWebArchive(file, false) { saved -> if (saved != null) zapisatStranitsu(path, title, saved) }
            } catch (ignored: Exception) {}
        }
        snimokZadacha = z
        h.postDelayed(z, 4000)
    }

    private fun zapisatStranitsu(path: String, title: String, file: String) {
        try {
            val old = JSONArray(prefs.getString("stranitsy", "[]")); val nov = JSONArray()
            nov.put(JSONObject().put("path", path).put("title", title).put("file", File(file).name).put("t", System.currentTimeMillis()))
            for (i in 0 until old.length()) {
                val o = old.getJSONObject(i)
                if (path == o.optString("path")) continue
                if (nov.length() < MAX_PAGES) nov.put(o)
                else File(dir, o.optString("file")).delete()
            }
            prefs.edit().putString("stranitsy", nov.toString()).apply()
        } catch (ignored: Exception) {}
    }

    private fun arhiv(path: String?): File? {
        try {
            val arr = JSONArray(prefs.getString("stranitsy", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (path == o.optString("path")) {
                    val f = File(dir, o.optString("file"))
                    return if (f.exists()) f else null
                }
            }
        } catch (ignored: Exception) {}
        return null
    }

    /** A saved page opens in the second window, read-only: no scripts, links lead back to the live site. */
    private fun otkrytArhiv(f: File, title: String?) {
        val p = WebView(a)
        val s = p.settings
        s.javaScriptEnabled = false
        s.allowFileAccess = true
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        p.setBackgroundColor(0xFF0B0C0E.toInt())
        p.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(w: WebView, r: WebResourceRequest): Boolean {
                val u = r.url
                if (u != null && HOST == u.host) {
                    val other = arhiv(u.path ?: "/")
                    if (other != null) { w.loadUrl(Uri.fromFile(other).toString()); return true }
                    a.zakrytOkno()
                    a.otkrytSayt(u.toString())
                    return true
                }
                return true
            }
        }
        a.otkrytOkno(p, "Сохранённая копия · $title")
        p.loadUrl(Uri.fromFile(f).toString())
    }

    // ---------- «Мои файлы»: what is still in the phone, removing several at once ----------

    /** false only when the phone surely no longer has the file (deleted in the gallery or the file manager). */
    private val estKesh = HashMap<String, Pair<Boolean, Long>>()
    private fun estVTelefone(uri: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(estKesh) { estKesh[uri]?.let { if (now - it.second < 30_000) return it.first } }
        val r = estProverit(uri)
        synchronized(estKesh) { estKesh[uri] = Pair(r, now) }
        return r
    }
    private fun estProverit(uri: String): Boolean {
        return try {
            a.contentResolver.query(Uri.parse(uri), arrayOf("_id"), null, null, null)?.use { it.count > 0 } ?: false
        } catch (e: SecurityException) { true } catch (e: IllegalArgumentException) { false } catch (e: Exception) { true }
    }

    private val faylyLock = Any()

    /** Journal entries; "net" marks a file the phone no longer gives (deleted, or the app was reinstalled); types fixed for old entries. */
    fun faylyVTelefone(): JSONArray {
        val out = JSONArray()
        try {
            val arr = JSONArray(prefs.getString("fayly", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (!estVTelefone(o.optString("uri"))) o.put("net", true)
                o.put("mime", tipPoImeni(o.optString("mime"), o.optString("name")))
                out.put(o)
            }
        } catch (ignored: Exception) {}
        return out
    }

    /** Takes entries off the list (the files themselves stay in the phone). The list before is kept for «Вернуть»,
     *  every removed entry also goes to a hidden backup ("faylyKorz", last 300). */
    fun ubratFayly(json: String?): Int {
        val uris = HashSet<String>()
        try { val q = JSONArray(json ?: "[]"); for (i in 0 until q.length()) q.optString(i).takeIf { it.isNotEmpty() }?.let { uris.add(it) } } catch (e: Exception) { return 0 }
        if (uris.isEmpty()) return 0
        synchronized(faylyLock) {
            val bylo = prefs.getString("fayly", "[]") ?: "[]"
            val arr = try { JSONArray(bylo) } catch (e: Exception) { return 0 }
            val korz = try { JSONArray(prefs.getString("faylyKorz", "[]")) } catch (e: Exception) { JSONArray() }
            val nov = JSONArray(); var n = 0
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (uris.contains(o.optString("uri"))) { n++; korz.put(JSONObject().put("t", System.currentTimeMillis()).put("x", o)) } else nov.put(o)
            }
            if (n == 0) return 0
            val k2 = JSONArray(); for (i in maxOf(0, korz.length() - 300) until korz.length()) k2.put(korz.opt(i))
            prefs.edit().putString("fayly", nov.toString()).putString("faylyOtmena", bylo).putString("faylyKorz", k2.toString()).apply()
            return n
        }
    }

    /** Undo the last removal: entries come back, files saved since stay on top. */
    fun vernutFayly(): Boolean {
        synchronized(faylyLock) {
            val s = try { JSONArray(prefs.getString("faylyOtmena", null) ?: return false) } catch (e: Exception) { return false }
            val cur = try { JSONArray(prefs.getString("fayly", "[]")) } catch (e: Exception) { JSONArray() }
            val bylo = HashSet<String>(); for (i in 0 until s.length()) s.optJSONObject(i)?.let { bylo.add(it.optString("uri")) }
            val o = JSONArray()
            for (i in 0 until cur.length()) { val c = cur.optJSONObject(i) ?: continue; if (!bylo.contains(c.optString("uri"))) o.put(c) }
            for (i in 0 until s.length()) if (o.length() < MAX_FILES) o.put(s.opt(i))
            prefs.edit().putString("fayly", o.toString()).remove("faylyOtmena").apply()
            return true
        }
    }

    // ---------- works made on the site (its library), read with the site sign-in ----------

    private fun zaprosSayt(put: String): Pair<Int, String> {
        val c = URL("https://$HOST$put").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 12000
            c.setRequestProperty("Accept", "application/json")
            CookieManager.getInstance().getCookie("https://$HOST/")?.let { c.setRequestProperty("Cookie", it) }
            c.setRequestProperty("User-Agent", "ArgedaApp/" + (try { a.packageManager.getPackageInfo(a.packageName, 0).versionName } catch (e: Exception) { "" }))
            val kod = c.responseCode
            val txt = try { (if (kod < 400) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
            return Pair(kod, txt)
        } finally { c.disconnect() }
    }

    /** Any reasonable answer shape of the site library -> [{id,url,img,mime,nazv,tekst,t,razdel}] */
    private fun spisokRabot(txt: String): JSONArray? {
        val arr: JSONArray = try {
            val t = txt.trim()
            if (t.startsWith("[")) JSONArray(t) else {
                val o = JSONObject(t)
                fun najti(x: JSONObject, d: Int): JSONArray? {
                    for (k in arrayOf("raboty", "fayly", "faily", "items", "spisok", "list", "data", "rows", "results", "zapisi")) {
                        x.optJSONArray(k)?.let { return it }
                        if (d < 2) x.optJSONObject(k)?.let { v -> najti(v, d + 1)?.let { return it } }
                    }
                    return null
                }
                najti(o, 0) ?: return null
            }
        } catch (e: Exception) { return null }
        fun pole(x: JSONObject, vararg k: String): String {
            for (n in k) { val v = x.opt(n); if (v is String && v.isNotEmpty() && v != "null") return v; if (v is Number) return v.toString() }
            return ""
        }
        fun polnyy(u: String): String = if (u.startsWith("/") && !u.startsWith("//")) "https://$HOST$u" else u
        fun vremya(s: String): Long {
            if (s.isEmpty()) return 0
            s.toLongOrNull()?.let { return if (it < 100000000000L) it * 1000 else it }
            return try {
                val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                f.timeZone = java.util.TimeZone.getTimeZone("UTC"); f.parse(s.take(19))?.time ?: 0
            } catch (e: Exception) { 0 }
        }
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            var url = pole(x, "url", "fileUrl", "file_url", "faylUrl", "ssylka", "src", "resultUrl", "result_url", "mediaUrl", "audioUrl", "videoUrl", "imageUrl", "put", "path")
            if (url.isEmpty()) for (k in arrayOf("urls", "fayly", "files", "rezultaty", "results")) {
                val a2 = x.optJSONArray(k) ?: continue
                val v = a2.opt(0)
                url = if (v is String) v else (v as? JSONObject)?.let { pole(it, "url", "src", "fileUrl") } ?: ""
                if (url.isNotEmpty()) break
            }
            val tekst = pole(x, "tekst", "text", "lyrics", "soderzhanie", "otvet")
            if (url.isEmpty() && tekst.isEmpty()) continue
            if (url.isNotEmpty() && !url.startsWith("https://") && !url.startsWith("/")) continue
            var mime = pole(x, "mime", "mimeType", "mime_type", "contentType")
            val tip = pole(x, "tip", "type", "vid", "kind", "razdel", "kategoriya").lowercase()
            if (mime.isEmpty() || !mime.contains("/")) mime = when {
                Regex("video|vide|rolik|kino|guby|klip").containsMatchIn(tip) -> "video/mp4"
                Regex("muz|audio|pesn|song|golos|voice|ozvuch|zvuk").containsMatchIn(tip) -> "audio/mpeg"
                Regex("kart|image|img|foto|photo|risun|infograf").containsMatchIn(tip) -> "image/jpeg"
                Regex("tekst|text|chat|nastavnik|dokument|doc").containsMatchIn(tip) && url.isEmpty() -> "text/plain"
                else -> tipPoImeni("", url).ifEmpty { if (url.isEmpty()) "text/plain" else "" }
            }
            out.put(JSONObject().put("id", pole(x, "id", "_id", "uuid").ifEmpty { url.ifEmpty { "t$i" } })
                .put("url", polnyy(url)).put("img", polnyy(pole(x, "preview", "prevyu", "thumb", "thumbnail", "oblozhka", "poster", "cover", "img", "image")))
                .put("mime", mime).put("nazv", pole(x, "nazv", "nazvanie", "title", "name", "prompt", "opisanie", "zapros"))
                .put("tekst", if (url.isEmpty()) tekst.take(20000) else "").put("razdel", tip)
                .put("t", vremya(pole(x, "createdAt", "created_at", "sozdano", "data", "date", "t", "vremya", "updatedAt"))))
        }
        return out
    }

    // ---------- bridge for the shell page ----------

    // ---------- «Мои тексты» песен: общие с сайтом (/muzyka/api/teksty, вход по cookie сайта) ----------

    private fun zaprosTeksty(metod: String, put: String, telo: JSONObject?): Pair<Int, String> {
        val c = URL("https://$HOST/muzyka/api/teksty$put").openConnection() as HttpURLConnection
        try {
            c.requestMethod = metod; c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("Accept", "application/json")
            CookieManager.getInstance().getCookie("https://$HOST/")?.let { c.setRequestProperty("Cookie", it) }
            c.setRequestProperty("User-Agent", "ArgedaApp/" + (try { a.packageManager.getPackageInfo(a.packageName, 0).versionName } catch (e: Exception) { "" }))
            if (telo != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(telo.toString().toByteArray(Charsets.UTF_8)) }
            }
            val kod = c.responseCode
            val txt = try { (if (kod < 400) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
            return Pair(kod, txt)
        } finally { c.disconnect() }
    }

    /** Any reasonable answer shape -> [{id,nazv,tekst,stil}] */
    private fun spisokTekstov(txt: String): JSONArray {
        val out = JSONArray()
        val arr: JSONArray? = try {
            val t = txt.trim()
            if (t.startsWith("[")) JSONArray(t) else {
                val o = JSONObject(t)
                fun najti(x: JSONObject): JSONArray? {
                    for (k in arrayOf("teksty", "spisok", "items", "data", "rows")) {
                        x.optJSONArray(k)?.let { return it }
                        x.optJSONObject(k)?.let { v -> najti(v)?.let { return it } }
                    }
                    return null
                }
                najti(o)
            }
        } catch (e: Exception) { null }
        if (arr == null) return out
        fun pole(x: JSONObject, vararg k: String): String { for (n in k) { val v = x.optString(n, ""); if (v.isNotEmpty() && v != "null") return v }; return "" }
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            val id = pole(x, "id", "tekstId", "tekst_id")
            if (id.isEmpty()) continue
            out.put(JSONObject().put("id", id).put("nazv", pole(x, "nazv", "nazvanie", "title", "name"))
                .put("tekst", pole(x, "tekst", "text", "lyrics", "soderzhanie")).put("stil", pole(x, "stil", "style")))
        }
        return out
    }

    private fun jsOtvet(fn: String, vararg args: String) {
        h.post { try { view.evaluateJavascript("window.$fn&&window.$fn(" + args.joinToString(",") + ")", null) } catch (ignored: Exception) {} }
    }

    private inner class Most {
        /** Texts saved on the site by this account; answer comes to window.mzTekstySayt(list|null). */
        @JavascriptInterface fun tekstySayt() {
            Thread {
                try {
                    val (kod, txt) = zaprosTeksty("GET", "", null)
                    jsOtvet("mzTekstySayt", if (kod == 200) spisokTekstov(txt).toString() else "null")
                } catch (e: Exception) { jsOtvet("mzTekstySayt", "null") }
            }.start()
        }

        /** Save one text on the site too: a new one (saytId empty) or a new version of an existing one. */
        @JavascriptInterface fun tekstNaSayt(lokId: String?, saytId: String?, nazv: String?, tekst: String?, stil: String?) {
            if (lokId == null || tekst.isNullOrEmpty()) return
            Thread {
                var id: String? = null
                try {
                    val t = JSONObject().put("nazv", nazv ?: "").put("nazvanie", nazv ?: "").put("title", nazv ?: "")
                        .put("tekst", tekst).put("text", tekst).put("stil", stil ?: "").put("style", stil ?: "")
                    val (kod, txt) = if (saytId.isNullOrEmpty()) zaprosTeksty("POST", "", t)
                                     else zaprosTeksty("PUT", "/" + Uri.encode(saytId), t)
                    if (kod in 200..299) {
                        id = saytId?.takeIf { it.isNotEmpty() } ?: try {
                            val o = JSONObject(txt)
                            o.optString("id").ifEmpty { o.optJSONObject("tekst")?.optString("id") ?: o.optJSONObject("data")?.optString("id") ?: "" }
                        } catch (e: Exception) { "" }
                    }
                } catch (ignored: Exception) {}
                jsOtvet("mzTekstSaytOtvet", JSONObject.quote(lokId), if (id.isNullOrEmpty()) "null" else JSONObject.quote(id))
            }.start()
        }

        @JavascriptInterface fun fayly(): String = faylyVTelefone().toString()
        @JavascriptInterface fun ubratFayly(json: String?): Int = this@Karkas.ubratFayly(json)
        @JavascriptInterface fun vernutFayly(): Boolean = this@Karkas.vernutFayly()

        /** Works from the site library (last answer is kept for offline). Answer: window.fSaytOtvet(list|null, kod). */
        @JavascriptInterface fun faylySaytKesh(): String = prefs.getString("faylySayt", "") ?: ""
        @JavascriptInterface fun faylySayt() {
            Thread {
                var otv = "null"; var kod = 0
                for (put in arrayOf("/api/biblioteka/spisok", "/api/moi-fayly")) {
                    try {
                        val (k, txt) = zaprosSayt(put); kod = k
                        if (k == 200) { val l = spisokRabot(txt); if (l != null) { otv = l.toString(); prefs.edit().putString("faylySayt", otv).apply(); break } }
                        if (k == 401 || k == 403) break
                    } catch (ignored: Exception) {}
                }
                jsOtvet("fSaytOtvet", otv, kod.toString())
            }.start()
        }
        @JavascriptInterface fun stranitsy(): String = prefs.getString("stranitsy", "[]") ?: "[]"
        @JavascriptInterface fun set(): Boolean = estSet(a)
        @JavascriptInterface fun temaSistemy(): String {
            val m = a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return if (m == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
        }
        @JavascriptInterface fun obnovlenie() { a.runOnUiThread { a.proveritObnovlenie() } }
        @JavascriptInterface fun versiya(): String =
            try { a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

        /** Try the site again; the shell hides itself once the page has loaded. */
        @JavascriptInterface fun povtorit() { a.runOnUiThread { a.povtoritSayt() } }

        /** Music of the shell: keeps the app alive in the background and mirrors to the notification. */
        @JavascriptInterface fun pleer(what: String?, title: String?, posMs: Int, durMs: Int) {
            a.runOnUiThread {
                if (what == "play") { pleerNash = true; a.askNotifications(); PleerService.send(a, PleerService.A_PLAY, title, posMs, durMs) }
                else if (!pleerNash) return@runOnUiThread
                else if (what == "pause") PleerService.send(a, PleerService.A_PAUSE, null, posMs, 0)
                else if (what == "seek") PleerService.send(a, PleerService.A_SEEK, null, posMs, 0)
                else if (what == "stop") { PleerService.send(a, PleerService.A_STOP_TIHO, null, 0, 0); pleerNash = false }
            }
        }

        @JavascriptInterface fun sostoyanie(): String = sost
        @JavascriptInterface fun startEkran(): String { val e = startEkran; startEkran = null; return e ?: "" }
        @JavascriptInterface fun otpustit() { a.runOnUiThread { zakrep = false; if (sost == "ok") skryt() } }

        /** A section of the live site; prompt (may be empty) is typed into the page's first text field. */
        @JavascriptInterface fun razdel(path: String?, prompt: String?) {
            if (path == null || !path.startsWith("/")) return
            a.runOnUiThread { a.otkrytRazdel(path, prompt) }
        }

        @JavascriptInterface fun zadaniya(): String = this@Karkas.zadaniya().toString()
        @JavascriptInterface fun dobavitZadanie(k: String?, path: String?, text: String?) {
            if (path == null || !path.startsWith("/") || text == null || text.trim().isEmpty()) return
            try {
                val z = this@Karkas.zadaniya()
                if (z.length() >= 30) return
                z.put(JSONObject().put("k", k).put("path", path).put("text", text.trim()).put("t", System.currentTimeMillis()))
                sohranitZadaniya(z)
            } catch (ignored: Exception) {}
        }
        @JavascriptInterface fun ubratZadanie(i: Int) { vzyatZadanie(i) }
        @JavascriptInterface fun otpravitZadanie(i: Int) {
            a.runOnUiThread {
                val o = vzyatZadanie(i)
                if (o != null) a.otkrytRazdel(o.optString("path", "/"), o.optString("text", ""))
            }
        }
        @JavascriptInterface fun pochta() {
            a.runOnUiThread {
                try { a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:info@argeda.ru"))) }
                catch (e: Exception) { Toast.makeText(a, "info@argeda.ru", Toast.LENGTH_LONG).show() }
            }
        }

        @JavascriptInterface fun kopiya(path: String?) {
            a.runOnUiThread {
                val f = arhiv(path)
                if (f != null) otkrytArhiv(f, path)
                else Toast.makeText(a, "Копии этой страницы нет — откройте её, когда сайт заработает", Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface fun otkrytFayl(uri: String?, mime: String?) {
            a.runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), if (mime.isNullOrEmpty()) "*/*" else mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    a.startActivity(i)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(a, "Нет приложения, чтобы открыть файл", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(a, "Файл удалён или недоступен", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface fun podelitsya(uri: String?, mime: String?) {
            a.runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_SEND).setType(if (mime.isNullOrEmpty()) "*/*" else mime)
                        .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    a.startActivity(Intent.createChooser(i, "Поделиться"))
                } catch (e: Exception) { Toast.makeText(a, "Не получилось поделиться", Toast.LENGTH_SHORT).show() }
            }
        }

        /** Песню по ссылке — файлом в мессенджер: скачать в кэш и отдать в «Поделиться». */
        @JavascriptInterface fun podelitsyaPesnei(url: String?, nazv: String?) {
            if (url == null) return
            if (!url.startsWith("https://")) { podelitsya(url, "audio/mpeg"); return }
            a.runOnUiThread { Toast.makeText(a, "Готовлю песню…", Toast.LENGTH_SHORT).show() }
            Thread {
                try {
                    val dir = File(a.cacheDir, "share"); dir.mkdirs()
                    for (old in dir.listFiles() ?: emptyArray()) if (System.currentTimeMillis() - old.lastModified() > 3600_000) old.delete()
                    val ras = Regex("\\.(mp3|wav|m4a)(\\?|$)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase() ?: "mp3"
                    val imya = (nazv ?: "Песня").replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(60).ifEmpty { "Песня" }
                    val f = File(dir, "$imya.$ras")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 60000
                    if (c.responseCode !in 200..299) throw Exception("код ${c.responseCode}")
                    c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                    val mime = when (ras) { "wav" -> "audio/wav"; "m4a" -> "audio/mp4"; else -> "audio/mpeg" }
                    val i = Intent(Intent.ACTION_SEND).setType(mime)
                        .putExtra(Intent.EXTRA_STREAM, CameraFileProvider.uriFor("share", f))
                        .putExtra(Intent.EXTRA_TITLE, imya)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    a.runOnUiThread { try { a.startActivity(Intent.createChooser(i, "Отправить песню")) } catch (e: Exception) { Toast.makeText(a, "Не получилось поделиться", Toast.LENGTH_SHORT).show() } }
                } catch (e: Exception) {
                    a.runOnUiThread { Toast.makeText(a, "Песня не скачалась — проверьте интернет", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        /** Картинку, ролик или песню по ссылке — файлом в мессенджер (WhatsApp, Telegram): скачать в кэш и отдать в «Поделиться». */
        @JavascriptInterface fun podelitsyaFaylom(url: String?, nazv: String?, mime: String?) {
            if (url == null) return
            val ras = Regex("\\.(jpe?g|png|webp|mp4|mov|mp3|wav|m4a)(\\?|$)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase()
                ?: when { mime?.startsWith("video/") == true -> "mp4"; mime?.startsWith("audio/") == true -> "mp3"; else -> "jpg" }
            val tip = when (ras) { "png" -> "image/png"; "webp" -> "image/webp"; "mp4" -> "video/mp4"; "mov" -> "video/quicktime"; "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "m4a" -> "audio/mp4"; else -> "image/jpeg" }
            val chto = when { tip.startsWith("video/") -> "ролик"; tip.startsWith("audio/") -> "песню"; else -> "картинку" }
            if (!url.startsWith("https://")) { podelitsya(url, tip); return }
            a.runOnUiThread { Toast.makeText(a, "Готовлю $chto…", Toast.LENGTH_SHORT).show() }
            Thread {
                try {
                    val dir = File(a.cacheDir, "share"); dir.mkdirs()
                    for (old in dir.listFiles() ?: emptyArray()) if (System.currentTimeMillis() - old.lastModified() > 3600_000) old.delete()
                    val imya = (nazv ?: "").replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(50).ifEmpty { "ARGEDA AI" }
                    val f = File(dir, "$imya.$ras")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 60000
                    if (c.responseCode !in 200..299) throw Exception("код ${c.responseCode}")
                    c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                    val i = Intent(Intent.ACTION_SEND).setType(tip)
                        .putExtra(Intent.EXTRA_STREAM, CameraFileProvider.uriFor("share", f))
                        .putExtra(Intent.EXTRA_TITLE, imya)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    a.runOnUiThread { try { a.startActivity(Intent.createChooser(i, "Отправить $chto")) } catch (e: Exception) { Toast.makeText(a, "Не получилось поделиться", Toast.LENGTH_SHORT).show() } }
                } catch (e: Exception) {
                    a.runOnUiThread { Toast.makeText(a, "Файл не скачался — проверьте интернет", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        @JavascriptInterface fun kopirovat(t: String?) { if (t != null) a.runOnUiThread { a.kopirovatTekst(t) } }

        @JavascriptInterface fun podelitsyaTekstom(t: String?) {
            if (t.isNullOrEmpty()) return
            a.runOnUiThread {
                try { a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Отправить текст")) }
                catch (e: Exception) { Toast.makeText(a, "Не получилось поделиться", Toast.LENGTH_SHORT).show() }
            }
        }

        @JavascriptInterface fun galereya() {
            a.runOnUiThread {
                try { a.startActivity(Intent(Intent.ACTION_VIEW).setType("image/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (e: Exception) { Toast.makeText(a, "Откройте «Галерея» → альбом ARGEDA AI", Toast.LENGTH_LONG).show() }
            }
        }
    }
}
