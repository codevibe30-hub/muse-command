package com.kuro.musecommand

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Muse Command v0.3 — prototipe.
 *
 * Muse (maks 2 akun, sesi terpisah) = otak. Web target bebas = tangan.
 * Agent memberi perintah lewat blok ```apk-command JSON``` di chat Muse;
 * aplikasi membacanya, minta setuju pemilik (default), menjalankan langkah
 * di WebView Target lewat injeksi JS, lalu membalikkan hasil ke agent.
 *
 * Batas jujur prototipe: selector composer Muse dan elemen web target
 * belum terbukti di halaman asli; semua kegagalan dilaporkan apa adanya
 * di log Command, tidak ada klaim berhasil palsu.
 */
class MainActivity : Activity() {

    private val bg = Color.parseColor("#0b0b0d")
    private val card = Color.parseColor("#17181c")
    private val card2 = Color.parseColor("#1c1d21")
    private val blue = Color.parseColor("#2f7bff")
    private val textMain = Color.WHITE
    private val textMuted = Color.parseColor("#9aa0aa")
    private val red = Color.parseColor("#ff3b30")
    private val green = Color.parseColor("#34c759")

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var museViews: Array<WebView>
    private lateinit var targetView: WebView
    private lateinit var musePane: FrameLayout
    private lateinit var targetPane: LinearLayout
    private lateinit var commandPane: LinearLayout
    private lateinit var tabButtons: Array<Button>
    private lateinit var accountButtons: Array<Button>
    private lateinit var targetUrlInput: EditText
    private lateinit var manualInput: EditText
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var autoSwitch: Switch
    private lateinit var statusView: TextView

    private var activeAccount = 0
    private var multiProfile = false
    // Baseline per akun, hanya sekali sesudah aplikasi start. Ganti akun
    // TIDAK boleh me-reset ini: di v0.1 reset itu menelan perintah baru
    // sebagai "perintah lama" tiap beliau berpindah akun 1/2.
    private val baselineDoneAccounts = booleanArrayOf(false, false)
    private val diagPerAccount = arrayOf("", "")
    private var lastDiagSignature = ""
    private var lastDiagAt = 0L
    private var running = false
    private var stopRequested = false
    private var pendingStepId: String? = null
    private var stepTimeout: Runnable? = null
    private val seenHashes = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("musecommand", Context.MODE_PRIVATE)
        seenHashes.addAll(prefs.getStringSet("seen", emptySet()) ?: emptySet())
        multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        val header = TextView(this).apply {
            text = "Muse Command"
            textSize = 20f
            setTextColor(textMain)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(14), dp(16), dp(4))
        }
        root.addView(header)
        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(textMuted)
            setPadding(dp(16), 0, dp(16), dp(8))
            text = if (multiProfile) {
                "Sesi akun terpisah. Login sendiri di tab Muse."
            } else {
                "WebView HP ini tidak mendukung sesi terpisah — 2 akun bisa tercampur."
            }
        }
        root.addView(statusView)

        val content = FrameLayout(this)
        root.addView(
            content,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        musePane = buildMusePane()
        targetPane = buildTargetPane()
        commandPane = buildCommandPane()
        content.addView(musePane, matchParent())
        content.addView(targetPane, matchParent())
        content.addView(commandPane, matchParent())

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(card)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        tabButtons = arrayOf("Muse", "Target", "Command").mapIndexed { i, label ->
            Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { showTab(i) }
                tabs.addView(
                    this,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(4), 0, dp(4), 0) }
                )
            }
        }.toTypedArray()
        root.addView(tabs)
        setContentView(root)

        showTab(0)
        restoreLog()
        log("Muse Command v0.3 siap. Perintah dari Muse dibaca otomatis dari kedua akun.")
        handler.postDelayed(pollRunnable, 6000)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- UI builders ----------

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun styleButton(b: Button, primary: Boolean = false) {
        b.isAllCaps = false
        b.setTextColor(if (primary) Color.WHITE else textMain)
        b.background = rounded(if (primary) blue else card2)
        b.setPadding(dp(12), dp(8), dp(12), dp(8))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWebView(profile: String): WebView {
        val wv = WebView(this)
        if (multiProfile) {
            try {
                WebViewCompat.setProfile(wv, profile)
            } catch (e: Exception) {
                log("Profil $profile gagal dipasang: ${e.message}")
            }
        }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest
            ): Boolean = false
        }
        return wv
    }

    private fun buildMusePane(): FrameLayout {
        val pane = FrameLayout(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        accountButtons = arrayOf("Akun 1", "Akun 2").mapIndexed { i, label ->
            Button(this).apply {
                text = label
                styleButton(this)
                setOnClickListener { switchAccount(i) }
                bar.addView(
                    this,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { setMargins(dp(4), 0, dp(4), 0) }
                )
            }
        }.toTypedArray()
        val reload = Button(this).apply {
            text = "Muat ulang"
            styleButton(this)
            setOnClickListener { museViews[activeAccount].reload() }
        }
        bar.addView(reload)
        column.addView(bar)

        val holder = FrameLayout(this)
        museViews = arrayOf(makeWebView("muse1"), makeWebView("muse2"))
        museViews.forEachIndexed { i, wv ->
            holder.addView(wv, matchParent())
            wv.visibility = if (i == 0) View.VISIBLE else View.GONE
            wv.loadUrl("https://muse.ai")
        }
        column.addView(
            holder,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        pane.addView(column, matchParent())
        paintAccountButtons()
        return pane
    }

    private fun buildTargetPane(): LinearLayout {
        val pane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        targetUrlInput = EditText(this).apply {
            hint = "Alamat web target, mis. https://labs.google/fx/tools/flow"
            setHintTextColor(textMuted)
            setTextColor(textMain)
            background = rounded(card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setSingleLine(true)
            setText(prefs.getString("targetUrl", "https://labs.google/fx/tools/flow"))
        }
        bar.addView(
            targetUrlInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val go = Button(this).apply {
            text = "Buka"
            styleButton(this, primary = true)
            setOnClickListener { openTarget(targetUrlInput.text.toString()) }
        }
        bar.addView(go)
        val reload = Button(this).apply {
            text = "↻"
            styleButton(this)
            setOnClickListener { targetView.reload() }
        }
        bar.addView(reload)
        pane.addView(bar)

        targetView = makeWebView("target")
        targetView.addJavascriptInterface(Bridge(), "MuseCommandBridge")
        targetView.setDownloadListener { url, _, contentDisposition, mime, _ ->
            handleDownload(url, contentDisposition, mime)
        }
        pane.addView(
            targetView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        targetView.loadUrl(
            prefs.getString("targetUrl", "https://labs.google/fx/tools/flow")!!
        )
        return pane
    }

    private fun buildCommandPane(): LinearLayout {
        val pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        val help = TextView(this).apply {
            text = "Muse memberi perintah lewat blok apk-command di chat. " +
                "Di sini bisa tes manual juga. Contoh:\n" +
                "{\"steps\":[{\"action\":\"open\",\"url\":\"https://example.com\"}," +
                "{\"action\":\"screenshot_text\"}]}"
            textSize = 12f
            setTextColor(textMuted)
            setPadding(0, 0, 0, dp(8))
        }
        pane.addView(help)

        manualInput = EditText(this).apply {
            hint = "Perintah manual (JSON / blok apk-command)"
            setHintTextColor(textMuted)
            setTextColor(textMain)
            background = rounded(card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 3
            gravity = Gravity.TOP
        }
        pane.addView(manualInput)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val run = Button(this).apply {
            text = "Jalanin manual"
            styleButton(this, primary = true)
            setOnClickListener {
                val steps = parseCommands(manualInput.text.toString())
                if (steps == null || steps.length() == 0) {
                    toast("Perintah tidak kebaca. Pakai JSON steps.")
                } else {
                    requestRun(steps, source = "manual")
                }
            }
        }
        row.addView(
            run,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, dp(4), 0) }
        )
        val stop = Button(this).apply {
            text = "Stop"
            styleButton(this)
            setTextColor(red)
            setOnClickListener {
                stopRequested = true
                log("Stop ditekan. Rangkaian berhenti sesudah langkah berjalan.")
            }
        }
        row.addView(
            stop,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(4), 0, 0, 0) }
        )
        pane.addView(row)

        autoSwitch = Switch(this).apply {
            text = "Jalanin otomatis tanpa minta setuju (perintah berbahaya tetap ditanya)"
            setTextColor(textMain)
            isChecked = prefs.getBoolean("autoRun", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("autoRun", checked).apply()
                log("Otomatis " + if (checked) "ON" else "OFF (minta setuju dulu)")
            }
        }
        pane.addView(autoSwitch)

        val sendLog = Button(this).apply {
            text = "Kirim log terakhir ke Muse"
            styleButton(this)
            setOnClickListener { sendToClaude(lastLogForClaude()) }
        }
        pane.addView(sendLog)

        val sendResult = Button(this).apply {
            text = "Kirim hasil download terakhir ke Muse (lampiran)"
            styleButton(this, primary = true)
            setOnClickListener { sendResultToClaude() }
        }
        pane.addView(sendResult)
        val resultNote = TextView(this).apply {
            text = "Hasil download dari Target dilampirkan ke chat Muse " +
                "supaya agent bisa menariknya ke VM. Jalur lampiran composer " +
                "belum terbukti di halaman Muse asli."
            textSize = 11f
            setTextColor(textMuted)
            setPadding(0, dp(4), 0, 0)
        }
        pane.addView(resultNote)

        logView = TextView(this).apply {
            textSize = 12f
            setTextColor(textMain)
            typeface = Typeface.MONOSPACE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(card)
        }
        logScroll = ScrollView(this).apply { addView(logView) }
        pane.addView(
            logScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                .apply { topMargin = dp(8) }
        )
        return pane
    }

    private fun showTab(index: Int) {
        musePane.visibility = if (index == 0) View.VISIBLE else View.GONE
        targetPane.visibility = if (index == 1) View.VISIBLE else View.GONE
        commandPane.visibility = if (index == 2) View.VISIBLE else View.GONE
        tabButtons.forEachIndexed { i, b -> styleButton(b, primary = i == index) }
    }

    private fun switchAccount(index: Int) {
        activeAccount = index
        museViews.forEachIndexed { i, wv ->
            wv.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        paintAccountButtons()
        log("Akun Muse aktif: ${index + 1}")
    }

    private fun paintAccountButtons() {
        if (!::accountButtons.isInitialized) return
        accountButtons.forEachIndexed { i, b ->
            styleButton(b, primary = i == activeAccount)
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- Target ----------

    private fun normalizeUrl(raw: String): String {
        var url = raw.trim()
        if (url.isEmpty()) return url
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        return url
    }

    private fun openTarget(raw: String) {
        val url = normalizeUrl(raw)
        if (url.isEmpty()) return
        prefs.edit().putString("targetUrl", url).apply()
        targetUrlInput.setText(url)
        targetView.loadUrl(url)
        log("Target dibuka: $url")
    }

    private fun handleDownload(url: String, disposition: String?, mime: String?) {
        val name = URLUtil.guessFileName(url, disposition, mime)
        log("Download mulai: $name")
        when {
            url.startsWith("blob:") || url.startsWith("data:") -> {
                val js = """
                    (function(){
                      fetch(${JSONObject.quote(url)}).then(function(r){return r.blob();})
                      .then(function(b){
                        var fr = new FileReader();
                        fr.onload = function(){
                          var s = String(fr.result);
                          MuseCommandBridge.onBlob(${JSONObject.quote(name)},
                            b.type || '', s.substring(s.indexOf(',')+1));
                        };
                        fr.readAsDataURL(b);
                      }).catch(function(e){
                        MuseCommandBridge.onBlobError(String(e));
                      });
                    })();
                """.trimIndent()
                targetView.evaluateJavascript(js, null)
            }
            else -> {
                try {
                    val req = DownloadManager.Request(Uri.parse(url)).apply {
                        setMimeType(mime)
                        addRequestHeader(
                            "Cookie",
                            CookieManager.getInstance().getCookie(url) ?: ""
                        )
                        setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS, "Muse Command/$name"
                        )
                        setTitle(name)
                    }
                    (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                        .enqueue(req)
                    rememberDownload(name, mime ?: "", null)
                    log("Download masuk antrean: Downloads/Muse Command/$name. " +
                        "Sesudah selesai, tombol Kirim hasil di tab Command " +
                        "melampirkannya ke Muse.")
                } catch (e: Exception) {
                    log("Download gagal: ${e.message}")
                }
            }
        }
    }

    private fun saveBlob(name: String, mime: String, base64: String) {
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size > 200 * 1024 * 1024) {
                log("Download blob terlalu besar, dibatalkan.")
                return
            }
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "hasil" }
            var savedUri: Uri? = null
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifEmpty { "application/octet-stream" })
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/Muse Command"
                    )
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("MediaStore menolak")
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                savedUri = uri
            } else {
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Muse Command")
                dir.mkdirs()
                val f = File(dir, safe)
                f.writeBytes(bytes)
                savedUri = Uri.fromFile(f)
            }
            rememberDownload(safe, mime, savedUri?.toString())
            log("Download tersimpan: Downloads/Muse Command/$safe (${bytes.size} byte). " +
                "Tombol Kirim hasil di tab Command melampirkannya ke Muse " +
                "supaya bisa ditarik ke VM.")
        } catch (e: Exception) {
            log("Simpan download gagal: ${e.message}")
        }
    }

    // ---------- Baca perintah dari Muse ----------

    private val pollRunnable = object : Runnable {
        override fun run() {
            pollClaude()
            handler.postDelayed(this, 5000)
        }
    }

    /**
     * Polling KEDUA akun Muse, bukan hanya yang aktif.
     *
     * Akar kegagalan v0.1 (log Baginda Raja 2026-12-23 18:24 WIB):
     * 1. Regex lama mewajibkan pagar ``` di innerText, padahal blok kode
     *    yang sudah dirender halaman chat tidak lagi membawa pagar itu —
     *    yang terlihat hanya label "apk-command" + isi JSON. Pola tidak
     *    pernah cocok, perintah tidak pernah terdeteksi.
     * 2. switchAccount() me-reset baseline, jadi perintah yang sudah ada
     *    di chat ditelan sebagai "perintah lama" tiap ganti akun 1/2.
     * 3. Hanya akun aktif yang dipolling.
     */
    private fun pollClaude() {
        if (running) return
        for (account in museViews.indices) pollAccount(account)
    }

    private fun pollAccount(account: Int) {
        val js = """
        (function(){
          var text = document.body ? document.body.innerText : '';
          var codes = document.querySelectorAll('pre,code').length;
          return JSON.stringify({
            text: text.slice(-60000),
            codeBlocks: codes,
            hasPattern: /apk[-_ ]?command/i.test(text),
            host: location.host,
            ready: document.readyState
          });
        })()
        """.trimIndent()
        museViews[account].evaluateJavascript(js) { raw ->
            val payload = try {
                val outer = JSONObject("{\"v\":$raw}").optString("v")
                if (outer.isEmpty()) null else JSONObject(outer)
            } catch (e: Exception) {
                null
            }
            if (payload == null) {
                diag(account, "halaman belum kebaca")
                return@evaluateJavascript
            }
            val text = payload.optString("text")
            val blocks = extractBlocks(text)
            diag(
                account,
                "blok kode ${payload.optInt("codeBlocks")}, pola apk-command " +
                    (if (payload.optBoolean("hasPattern")) "ada" else "tidak ada") +
                    ", perintah kebaca ${blocks.size}, host " +
                    payload.optString("host").ifEmpty { "-" }
            )
            if (text.isEmpty()) return@evaluateJavascript
            if (!baselineDoneAccounts[account]) {
                baselineDoneAccounts[account] = true
                blocks.forEach { seenHashes.add(commandHash(it)) }
                persistSeen()
                if (blocks.isNotEmpty()) {
                    log(
                        "Akun ${account + 1}: perintah lama di chat dilewati " +
                            "(${blocks.size}), nunggu perintah baru."
                    )
                }
                return@evaluateJavascript
            }
            for (block in blocks) {
                val h = commandHash(block)
                if (seenHashes.contains(h)) continue
                seenHashes.add(h)
                persistSeen()
                val steps = parseCommands(block)
                if (steps == null || steps.length() == 0) {
                    log(
                        "Akun ${account + 1}: pola apk-command ketemu tapi " +
                            "JSON steps tidak kebaca."
                    )
                } else {
                    log(
                        "Perintah baru dari Muse akun ${account + 1}: " +
                            "${steps.length()} langkah."
                    )
                    requestRun(steps, source = "muse", account = account)
                }
            }
        }
    }

    /**
     * Diagnostik polling ringkas tanpa isi chat: ditulis saat keadaan
     * berubah atau tiap 30 detik, supaya log tidak banjir tiap 5 detik.
     */
    private fun diag(account: Int, state: String) {
        diagPerAccount[account] = "akun ${account + 1}: $state"
        val signature = diagPerAccount.joinToString(" | ")
        val now = System.currentTimeMillis()
        if (signature != lastDiagSignature || now - lastDiagAt >= 30000) {
            lastDiagSignature = signature
            lastDiagAt = now
            log("Polling Muse — $signature")
        }
    }

    /**
     * Ekstraksi toleran dari seluruh teks halaman chat:
     * - blok berpagar ```apk-command ... ``` (teks polos/manual),
     * - label "apk-command" hasil render blok kode + JSON sesudahnya,
     * - JSON {"steps":[...]} polos tanpa label,
     * dengan JSON diambil seimbang kurungnya walau terpotong baris.
     */
    private fun extractBlocks(text: String): List<String> {
        val out = mutableListOf<String>()
        val normalized = normalizeCommandText(text)
        val label = Regex("(?i)apk[-_ ]?command")
        for (match in label.findAll(normalized)) {
            val json = extractBalancedJson(normalized, match.range.last + 1)
            if (json != null && json !in out) out.add(json)
        }
        var searchFrom = 0
        while (true) {
            val idx = normalized.indexOf("\"steps\"", searchFrom)
            if (idx < 0) break
            val brace = normalized.lastIndexOf('{', idx)
            if (brace >= 0) {
                val json = extractBalancedJson(normalized, brace)
                if (json != null && json !in out) out.add(json)
            }
            searchFrom = idx + 7
        }
        return out
    }

    private fun normalizeCommandText(text: String): String = text
        .replace('\u201C', '"').replace('\u201D', '"')
        .replace('\u2018', '\'').replace('\u2019', '\'')
        .replace("\u00A0", " ")

    /** Ambil objek/array JSON seimbang mulai dari { atau [ pertama. */
    private fun extractBalancedJson(text: String, from: Int): String? {
        var start = -1
        var i = from
        while (i < text.length && i < from + 400) {
            if (text[i] == '{' || text[i] == '[') { start = i; break }
            i++
        }
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var j = start
        while (j < text.length) {
            val c = text[j]
            when {
                escaped -> escaped = false
                c == '\\' && inString -> escaped = true
                c == '"' -> inString = !inString
                !inString && (c == '{' || c == '[') -> depth++
                !inString && (c == '}' || c == ']') -> {
                    depth--
                    if (depth == 0) return text.substring(start, j + 1)
                }
            }
            j++
        }
        return null
    }

    /** Hash dedupe dari isi perintah ternormalisasi, bukan teks mentah. */
    private fun commandHash(block: String): String {
        val steps = parseCommands(block)
        val canonical = steps?.toString()
            ?: normalizeCommandText(block).replace(Regex("\\s+"), "")
        return hash(canonical)
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun persistSeen() {
        prefs.edit().putStringSet("seen", seenHashes.toList().takeLast(200).toSet()).apply()
    }

    /** Terima blok apk-command, {"steps":[...]}, [...] atau satu objek aksi. */
    private fun parseCommands(raw: String): JSONArray? {
        var s = normalizeCommandText(raw).trim()
            .removePrefix("```apk-command").removePrefix("```")
            .removeSuffix("```").trim()
        if (!s.startsWith("{") && !s.startsWith("[")) {
            val blocks = extractBlocks(s)
            if (blocks.isNotEmpty()) s = blocks.last()
        }
        // Toleransi koma menggantung sebelum } atau ].
        s = s.replace(Regex(",\\s*([}\\]])"), "$1")
        return try {
            when {
                s.startsWith("[") -> JSONArray(s)
                s.startsWith("{") -> {
                    val obj = JSONObject(s)
                    when {
                        obj.has("steps") -> obj.getJSONArray("steps")
                        obj.has("action") -> JSONArray().put(obj)
                        else -> null
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- Jalankan perintah ----------

    private val dangerousWords = listOf(
        "hapus", "delete", "bayar", "pay", "checkout", "beli", "buy",
        "login", "sign in", "masuk akun", "transfer", "kirim uang",
        "password", "otp", "verifikasi pembayaran"
    )

    private fun isDangerous(steps: JSONArray): Boolean {
        val s = steps.toString().lowercase(Locale.ROOT)
        return dangerousWords.any { s.contains(it) }
    }

    private fun describe(steps: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until steps.length()) {
            val o = steps.optJSONObject(i) ?: continue
            sb.append(i + 1).append(". ").append(o.optString("action"))
            val detail = o.optString("text").ifEmpty {
                o.optString("url").ifEmpty { o.optString("selector") }
            }
            if (detail.isNotEmpty()) sb.append(" — ").append(detail.take(80))
            sb.append("\n")
        }
        return sb.toString().trim()
    }

    private fun requestRun(steps: JSONArray, source: String, account: Int = activeAccount) {
        if (running) {
            log("Masih ada rangkaian jalan, perintah baru ditolak.")
            return
        }
        val dangerous = isDangerous(steps)
        val auto = prefs.getBoolean("autoRun", false)
        if (auto && !dangerous) {
            runSteps(steps, source, account)
            return
        }
        showTab(2)
        AlertDialog.Builder(this)
            .setTitle(
                if (dangerous) "Perintah berbahaya — setujui?"
                else "Jalanin perintah ini?"
            )
            .setMessage(describe(steps))
            .setPositiveButton("Jalanin") { _, _ -> runSteps(steps, source, account) }
            .setNegativeButton("Tolak") { _, _ ->
                log("Perintah ditolak pemilik.")
                if (source == "muse") {
                    sendToClaude("[Muse Command] Perintah ditolak pemilik, tidak dijalankan.", account)
                }
            }
            .show()
    }

    private fun runSteps(steps: JSONArray, source: String, account: Int = activeAccount) {
        running = true
        stopRequested = false
        showTab(1)
        log("Mulai ${steps.length()} langkah (sumber: $source).")
        val results = mutableListOf<String>()
        runStep(steps, 0, source, account, results)
    }

    private fun runStep(
        steps: JSONArray, index: Int, source: String, account: Int, results: MutableList<String>
    ) {
        if (stopRequested || index >= steps.length()) {
            finishRun(source, account, results, stopped = stopRequested)
            return
        }
        val step = steps.optJSONObject(index) ?: JSONObject()
        val action = step.optString("action")
        log("Langkah ${index + 1}/${steps.length()}: $action")
        val id = "step-$index-${System.currentTimeMillis()}"
        pendingStepId = id
        stepTimeout?.let { handler.removeCallbacks(it) }
        val timeoutMs = when (action) {
            "wait" -> (step.optLong("ms", 3000) + 10000).coerceAtMost(180000)
            "open" -> 45000
            else -> 60000
        }
        val timeout = Runnable {
            if (pendingStepId == id) {
                pendingStepId = null
                val msg = "timeout ${timeoutMs / 1000} dtk"
                log("  gagal: $msg")
                results.add("${index + 1}. $action: GAGAL $msg")
                handler.postDelayed(
                    { runStep(steps, index + 1, source, account, results) }, 800
                )
            }
        }
        stepTimeout = timeout
        handler.postDelayed(timeout, timeoutMs)

        StepCallback.current = { result ->
            if (pendingStepId == id) {
                pendingStepId = null
                stepTimeout?.let { handler.removeCallbacks(it) }
                log("  $result")
                results.add("${index + 1}. $action: $result")
                handler.postDelayed(
                    { runStep(steps, index + 1, source, account, results) }, 800
                )
            }
        }

        when (action) {
            "open" -> {
                val url = normalizeUrl(step.optString("url"))
                if (url.isEmpty()) {
                    StepCallback.current?.invoke("GAGAL url kosong")
                } else {
                    prefs.edit().putString("targetUrl", url).apply()
                    targetUrlInput.setText(url)
                    targetView.loadUrl(url)
                    handler.postDelayed({
                        StepCallback.current?.invoke("OK dibuka $url")
                    }, 3500)
                }
            }
            "wait" -> {
                val ms = step.optLong("ms", 3000).coerceIn(0, 170000)
                handler.postDelayed({
                    StepCallback.current?.invoke("OK tunggu ${ms}ms")
                }, ms)
            }
            "click", "type", "scroll", "screenshot_text", "download" -> {
                targetView.evaluateJavascript(stepJs(id, step), null)
            }
            else -> StepCallback.current?.invoke("GAGAL aksi tidak dikenal: $action")
        }
    }

    private fun finishRun(source: String, account: Int, results: List<String>, stopped: Boolean) {
        running = false
        val summary = buildString {
            append("[Muse Command] Hasil perintah")
            if (stopped) append(" (dihentikan pemilik)")
            append(":\n")
            results.forEach { append(it).append("\n") }
            append("URL target sekarang: ").append(targetView.url ?: "-")
        }
        log(summary)
        showTab(2)
        if (source == "muse") sendToClaude(summary, account)
    }

    /** JS satu langkah di Target; hasil balik lewat bridge. */
    private fun stepJs(id: String, step: JSONObject): String {
        val payload = JSONObject.quote(step.toString())
        return """
        (function(){
          var ID = ${JSONObject.quote(id)};
          var S = JSON.parse($payload);
          function done(msg){ MuseCommandBridge.onStep(ID, String(msg).slice(0,1500)); }
          function visible(el){
            if(!el) return false;
            var r = el.getBoundingClientRect();
            var st = getComputedStyle(el);
            return r.width>0 && r.height>0 && st.visibility!=='hidden' && st.display!=='none';
          }
          function bySelector(){
            if(!S.selector) return null;
            try { return document.querySelector(S.selector); } catch(e){ return null; }
          }
          function labelOf(el){
            return ((el.innerText || '') + ' ' + (el.value || '') + ' ' +
              (el.getAttribute('placeholder') || '') + ' ' +
              (el.getAttribute('aria-label') || '') + ' ' +
              (el.getAttribute('title') || '')).trim().toLowerCase();
          }
          function interactive(el){
            var cur = el;
            while(cur && cur !== document.body){
              if(cur.matches && cur.matches(
                'button,a,[role="button"],[role="textbox"],textarea,input,' +
                '[contenteditable]:not([contenteditable="false"]),[tabindex]'))
                return cur;
              cur = cur.parentElement;
            }
            return el;
          }
          function byText(){
            if(!S.text) return null;
            var want = String(S.text).toLowerCase();
            var els = document.querySelectorAll(
              'button,a,[role="button"],[role="textbox"],textarea,input,' +
              '[contenteditable]:not([contenteditable="false"]),' +
              '[aria-label],[placeholder],[title]');
            var best = null, bestScore = -1;
            for(var i=0;i<els.length;i++){
              var el = els[i];
              if(!visible(el)) continue;
              var label = labelOf(el);
              if(!label || label.indexOf(want) < 0) continue;
              var score = label === want ? 100 : 50;
              if((el.getAttribute('placeholder') || '').toLowerCase() === want)
                score += 40;
              if((el.getAttribute('aria-label') || '').toLowerCase() === want)
                score += 40;
              score -= Math.min(30, label.length / 20);
              if(score > bestScore){ bestScore = score; best = el; }
            }
            return best ? interactive(best) : null;
          }
          function promptCandidates(){
            var els = document.querySelectorAll(
              'textarea,[contenteditable]:not([contenteditable="false"]),' +
              '[role="textbox"],input[type="text"],input[type="search"],input:not([type])');
            var out = [];
            var hint = /(buat|create|prompt|deskripsi|ingin|tulis|message|pesan|describe|generate)/i;
            for(var i=0;i<els.length;i++){
              var el = els[i];
              if(!visible(el) || el.disabled || el.readOnly) continue;
              var ph = el.getAttribute('placeholder') || '';
              var aria = el.getAttribute('aria-label') || '';
              var r = el.getBoundingClientRect();
              var score = 0;
              if(S.placeholder && (ph + ' ' + aria).toLowerCase()
                  .indexOf(String(S.placeholder).toLowerCase()) >= 0) score += 100;
              if(hint.test(ph + ' ' + aria)) score += 60;
              if(el.tagName === 'TEXTAREA') score += 25;
              if(el.isContentEditable) score += 20;
              if(el.getAttribute('role') === 'textbox') score += 15;
              score += Math.min(25, r.bottom / Math.max(1, window.innerHeight) * 25);
              score += Math.min(15, r.width / Math.max(1, window.innerWidth) * 15);
              if(/search|cari|email|password|nama|name/i.test(ph + ' ' + aria))
                score -= 50;
              out.push({el: el, score: score, ph: ph, aria: aria});
            }
            out.sort(function(a,b){ return b.score - a.score; });
            return out;
          }
          function candidateDiag(cands){
            if(!cands.length) return 'kandidat 0';
            var parts = [];
            for(var i=0;i<Math.min(3, cands.length);i++){
              var c = cands[i];
              parts.push(c.el.tagName.toLowerCase() +
                (c.el.getAttribute('role') ? '/' + c.el.getAttribute('role') : '') +
                ' ph="' + (c.ph || c.aria || '-').slice(0,40) + '" skor ' +
                Math.round(c.score));
            }
            return 'kandidat ' + cands.length + ': ' + parts.join(' | ');
          }
          function inputEl(){
            var el = bySelector();
            if(el) return el;
            var cands = promptCandidates();
            return cands.length ? cands[0].el : null;
          }
          function currentValue(el){
            return el.isContentEditable
              ? (el.innerText || el.textContent || '')
              : (el.value || '');
          }
          function setValue(el, value){
            el.focus();
            if(el.isContentEditable){
              document.execCommand('selectAll', false, null);
              if(!document.execCommand('insertText', false, value)){
                el.textContent = value;
              }
            } else {
              var proto = el.tagName === 'TEXTAREA'
                ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
              var setter = Object.getOwnPropertyDescriptor(proto, 'value');
              if(setter && setter.set) setter.set.call(el, value);
              else el.value = value;
            }
            el.dispatchEvent(new InputEvent('input', {bubbles:true, data:value}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
          }
          try {
            if(S.action === 'click' || S.action === 'download'){
              if(S.action === 'download' && S.url){
                var a = document.createElement('a');
                a.href = S.url; a.download = '';
                document.body.appendChild(a); a.click(); a.remove();
                done('OK download dipicu ' + S.url);
                return;
              }
              var el = bySelector() || byText();
              if(!el){ done('GAGAL elemen klik tidak ketemu: ' + (S.text || S.selector || '') +
                ' (' + candidateDiag(promptCandidates()) + ')'); return; }
              el.scrollIntoView({block:'center'});
              setTimeout(function(){
                el.focus && el.focus();
                el.click();
                done('OK klik ' + ((el.getAttribute('placeholder') ||
                  el.getAttribute('aria-label') || el.innerText || el.value ||
                  el.tagName) + '').trim().slice(0,80));
              }, 300);
            } else if(S.action === 'type'){
              // Isi bisa di S.value ATAU S.text (perintah agent memakai text);
              // S.placeholder khusus penunjuk kotak. Kosong = gagal, bukan OK.
              var value = String(S.value != null ? S.value : (S.text || ''));
              if(!value){ done('GAGAL type tanpa isi (value/text kosong)'); return; }
              var cands = promptCandidates();
              var input = bySelector() || (cands.length ? cands[0].el : null);
              if(!input){ done('GAGAL kotak prompt tidak ketemu (' +
                candidateDiag(cands) + ')'); return; }
              var attempt = 0;
              function tryFill(){
                attempt++;
                input.scrollIntoView({block:'center'});
                input.focus && input.focus();
                input.click && input.click();
                setTimeout(function(){
                  setValue(input, value);
                  setTimeout(function(){
                    var now = currentValue(input).trim();
                    if(now.indexOf(value.trim().slice(0,40)) >= 0){
                      if(S.submit){
                        input.dispatchEvent(new KeyboardEvent('keydown',
                          {key:'Enter', code:'Enter', keyCode:13, bubbles:true}));
                        done('OK isi terverifikasi + Enter: ' + value.slice(0,80));
                      } else {
                        done('OK isi terverifikasi: ' + value.slice(0,80));
                      }
                    } else if(attempt < 2){
                      // Kotak mungkin belum aktif: klik kandidat lalu isi ulang.
                      var c2 = promptCandidates();
                      if(c2.length) input = c2[0].el;
                      tryFill();
                    } else {
                      done('GAGAL isi tidak masuk (kotak tetap "' +
                        now.slice(0,40) + '", ' + candidateDiag(cands) + ')');
                    }
                  }, 400);
                }, 350);
              }
              tryFill();
            } else if(S.action === 'scroll'){
              var y = S.y != null ? Number(S.y)
                : (S.direction === 'up' ? -window.innerHeight : window.innerHeight);
              window.scrollBy({top:y, behavior:'smooth'});
              setTimeout(function(){ done('OK scroll ke y=' + Math.round(window.scrollY)); }, 600);
            } else if(S.action === 'screenshot_text'){
              var txt = (document.body ? document.body.innerText : '')
                .replace(/\s+/g,' ').trim().slice(0,1200);
              done('OK ' + document.title + ' | ' + location.href + ' | ' + txt);
            } else {
              done('GAGAL aksi tidak dikenal di JS: ' + S.action);
            }
          } catch(e){ done('GAGAL ' + e); }
        })();
        """.trimIndent()
    }

    object StepCallback {
        var current: ((String) -> Unit)? = null
    }

    inner class Bridge {
        @JavascriptInterface
        fun onStep(id: String, result: String) {
            handler.post { StepCallback.current?.invoke(result) }
        }

        @JavascriptInterface
        fun onBlob(name: String, mime: String, base64: String) {
            handler.post { saveBlob(name, mime, base64) }
        }

        @JavascriptInterface
        fun onBlobError(err: String) {
            handler.post { log("Download blob gagal: $err") }
        }
    }

    // ---------- Balikkan hasil ke Muse ----------

    private fun rememberDownload(name: String, mime: String, uri: String?) {
        prefs.edit()
            .putString("lastDownloadName", name)
            .putString("lastDownloadMime", mime)
            .putString("lastDownloadUri", uri ?: "")
            .putLong("lastDownloadAt", System.currentTimeMillis())
            .apply()
    }

    /**
     * Lampirkan hasil download terakhir ke chat Muse supaya agent di VM
     * menerima file itu. Tanpa server upload: file dibaca dari Downloads
     * milik aplikasi sendiri, diubah base64, lalu disuntikkan sebagai
     * File ke input lampiran composer Muse (DataTransfer).
     * Jujur: selector input lampiran Muse belum terbukti; kegagalan
     * dilaporkan di log, tidak diklaim terkirim.
     */
    private fun sendResultToClaude() {
        val name = prefs.getString("lastDownloadName", "") ?: ""
        val mime = prefs.getString("lastDownloadMime", "") ?: ""
        val uriStr = prefs.getString("lastDownloadUri", "") ?: ""
        if (name.isEmpty()) {
            toast("Belum ada hasil download dari Target.")
            log("Kirim hasil: belum ada download tercatat.")
            return
        }
        Thread {
            var bytes: ByteArray? = null
            var source = ""
            try {
                if (uriStr.isNotEmpty()) {
                    contentResolver.openInputStream(Uri.parse(uriStr))?.use {
                        bytes = it.readBytes()
                    }
                    source = uriStr
                }
                if (bytes == null && Build.VERSION.SDK_INT >= 29) {
                    // DownloadManager menyimpan ke Downloads publik; cari
                    // file milik aplikasi ini berdasarkan nama.
                    val projection = arrayOf(
                        MediaStore.Downloads._ID,
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.RELATIVE_PATH
                    )
                    contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        projection,
                        MediaStore.Downloads.DISPLAY_NAME + "=?",
                        arrayOf(name), null
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val path = cursor.getString(2) ?: ""
                            if (path.contains("Muse Command")) {
                                val id = cursor.getLong(0)
                                val uri = Uri.withAppendedPath(
                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                    id.toString()
                                )
                                contentResolver.openInputStream(uri)?.use {
                                    bytes = it.readBytes()
                                }
                                source = "Downloads/Muse Command/$name"
                                break
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                handler.post { log("Kirim hasil: baca file gagal: ${e.message}") }
                return@Thread
            }
            val data = bytes
            handler.post {
                when {
                    data == null -> log(
                        "Kirim hasil: file $name tidak ketemu/terbaca di " +
                            "Downloads/Muse Command (mungkin download belum selesai)."
                    )
                    data.size > 25 * 1024 * 1024 -> log(
                        "Kirim hasil: $name ${data.size} byte terlalu besar " +
                            "untuk lampiran chat (batas prototipe 25 MB)."
                    )
                    else -> {
                        log(
                            "Kirim hasil ke Muse: $name, ${data.size} byte, " +
                                "sumber $source. Melampirkan ke composer akun " +
                                "${activeAccount + 1}…"
                        )
                        attachToClaude(name, mime, data)
                    }
                }
            }
        }.start()
    }

    private fun attachToClaude(name: String, mime: String, bytes: ByteArray) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val note = "[Muse Command] Hasil dari web target terlampir: $name " +
            "(${bytes.size} byte, tersimpan di Downloads/Muse Command). " +
            "Tarik file ini ke VM."
        val js = """
        (function(){
          var NAME = ${JSONObject.quote(name)};
          var MIME = ${JSONObject.quote(mime.ifEmpty { "application/octet-stream" })};
          var B64 = ${JSONObject.quote(b64)};
          var NOTE = ${JSONObject.quote(note)};
          var tries = 0;
          function bin(){
            var raw = atob(B64);
            var arr = new Uint8Array(raw.length);
            for(var i=0;i<raw.length;i++) arr[i] = raw.charCodeAt(i);
            return arr;
          }
          function attempt(){
            tries++;
            var inputs = document.querySelectorAll('input[type="file"]');
            var input = inputs.length ? inputs[inputs.length-1] : null;
            if(!input){
              if(tries < 15){ setTimeout(attempt, 1000); }
              return;
            }
            try {
              var file = new File([bin()], NAME, {type: MIME});
              var dt = new DataTransfer();
              dt.items.add(file);
              input.files = dt.files;
              input.dispatchEvent(new Event('change', {bubbles:true}));
              input.dispatchEvent(new Event('input', {bubbles:true}));
            } catch(e){ return; }
            setTimeout(function(){
              var els = document.querySelectorAll(
                'textarea,[contenteditable="true"],[contenteditable=""],[role="textbox"]');
              var box = els.length ? els[els.length-1] : null;
              if(box){
                box.focus();
                if(box.isContentEditable){
                  document.execCommand('insertText', false, NOTE);
                } else {
                  var setter = Object.getOwnPropertyDescriptor(
                    HTMLTextAreaElement.prototype, 'value');
                  if(setter && setter.set) setter.set.call(box, NOTE);
                  else box.value = NOTE;
                }
                box.dispatchEvent(new InputEvent('input', {bubbles:true, data:NOTE}));
              }
              setTimeout(function(){
                var btns = document.querySelectorAll('button,[role="button"]');
                for(var i=0;i<btns.length;i++){
                  var label = (btns[i].getAttribute('aria-label') ||
                    btns[i].innerText || '').toLowerCase();
                  if(/send|kirim/.test(label)){ btns[i].click(); break; }
                }
              }, 800);
            }, 600);
          }
          attempt();
        })();
        """.trimIndent()
        museViews[activeAccount].evaluateJavascript(js, null)
        log("Lampiran disuntikkan ke composer Muse. Belum terbukti di " +
            "halaman asli — cek chat Muse: kalau file+catatan tidak " +
            "muncul/terkirim, jalur lampiran belum cocok dan file tetap " +
            "aman di Downloads/Muse Command/$name.")
        showTab(0)
    }

    private fun sendToClaude(message: String, account: Int = activeAccount) {
        val wv = museViews[account]
        val js = """
        (function(){
          var MSG = ${JSONObject.quote(message.take(3500))};
          var tries = 0;
          function visible(el){
            if(!el) return false;
            var r = el.getBoundingClientRect();
            return r.width>0 && r.height>0;
          }
          function composer(){
            var els = document.querySelectorAll(
              'textarea,[contenteditable="true"],[contenteditable=""],[role="textbox"]');
            var best = null, bestScore = -1;
            for(var i=0;i<els.length;i++){
              var el = els[i];
              if(!visible(el)) continue;
              var ph = (el.getAttribute('placeholder') ||
                el.getAttribute('aria-label') || '').toLowerCase();
              var score = el.getBoundingClientRect().bottom;
              if(/pesan|message|chat|tulis|ask|reply|balas/.test(ph)) score += 100000;
              if(score > bestScore){ bestScore = score; best = el; }
            }
            return best;
          }
          function setValue(el, value){
            el.focus();
            if(el.isContentEditable){
              document.execCommand('selectAll', false, null);
              if(!document.execCommand('insertText', false, value)){
                el.textContent = value;
              }
            } else {
              var setter = Object.getOwnPropertyDescriptor(
                HTMLTextAreaElement.prototype, 'value');
              if(setter && setter.set) setter.set.call(el, value);
              else el.value = value;
            }
            el.dispatchEvent(new InputEvent('input', {bubbles:true, data:value}));
          }
          function attempt(){
            tries++;
            var box = composer();
            if(!box){
              if(tries < 20){ setTimeout(attempt, 1000); }
              return;
            }
            setValue(box, MSG);
            setTimeout(function(){
              var btns = document.querySelectorAll('button,[role="button"]');
              var send = null;
              for(var i=0;i<btns.length;i++){
                var label = (btns[i].getAttribute('aria-label') ||
                  btns[i].innerText || '').toLowerCase();
                if(visible(btns[i]) && /send|kirim/.test(label)){ send = btns[i]; break; }
              }
              if(send) send.click();
              else box.dispatchEvent(new KeyboardEvent('keydown',
                {key:'Enter', code:'Enter', keyCode:13, bubbles:true}));
            }, 400);
          }
          attempt();
        })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
        log("Hasil dikirim balik ke Muse (akun ${account + 1}). " +
            "Kalau tidak muncul di chat, selector composer belum cocok — " +
            "salin dari log ini manual.")
    }

    // ---------- Log ----------

    private fun restoreLog() {
        val saved = prefs.getString("log", "") ?: ""
        if (saved.isNotEmpty()) logView.text = saved
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "[$time] $msg"
        val current = logView.text?.toString() ?: ""
        val next = (if (current.isEmpty()) line else current + "\n" + line)
            .takeLast(30000)
        logView.text = next
        prefs.edit().putString("log", next).apply()
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun lastLogForClaude(): String {
        val text = logView.text?.toString() ?: ""
        return "[Muse Command] Log terakhir:\n" + text.takeLast(2500)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val wv = when {
            musePane.visibility == View.VISIBLE -> museViews[activeAccount]
            targetPane.visibility == View.VISIBLE -> targetView
            else -> null
        }
        if (wv != null && wv.canGoBack()) wv.goBack()
        else super.onBackPressed()
    }
}
