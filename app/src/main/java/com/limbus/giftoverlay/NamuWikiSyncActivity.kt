package com.limbus.giftoverlay

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.databinding.ActivityNamuSyncBinding
import com.limbus.giftoverlay.service.OverlayCaptureService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class NamuWikiSyncActivity : AppCompatActivity() {

    companion object {
        private const val NAMU_GIFT_URL =
            "https://namu.wiki/w/Limbus%20Company/%EA%B1%B0%EC%9A%B8%20%EB%8D%98%EC%A0%84/E.G.O%20%EA%B8%B0%ED%94%84%ED%8A%B8/%ED%8A%B9%EC%A0%95%20%ED%85%8C%EB%A7%88%ED%8C%A9%20%EC%A0%84%EC%9A%A9%20%EA%B8%B0%ED%94%84%ED%8A%B8"
    }

    data class FoundIcon(
        val name: String = "",
        val url: String = ""
    )

    private lateinit var binding: ActivityNamuSyncBinding
    private lateinit var repository: PackRepository
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val gson = Gson()
    private var isDownloading = false
    private var webViewUserAgent: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNamuSyncBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }

        val webView = binding.webViewNamu
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        webViewUserAgent = webView.settings.userAgentString.orEmpty()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(NamuBridge(), "NamuBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!isDownloading) {
                    binding.tvSyncStatus.text =
                        "문서 로드 완료! 기프트 목록이 보이면 아래 [일괄 저장] 버튼을 눌러주세요."
                }
            }
        }

        binding.btnExtractIcons.setOnClickListener {
            if (isDownloading) return@setOnClickListener
            triggerExtraction()
        }

        binding.btnCloseSync.setOnClickListener {
            finish()
        }

        webView.loadUrl(NAMU_GIFT_URL)
    }

    private fun triggerExtraction() {
        val allNames = repository.getAllPacks()
            .flatMap { it.gifts }
            .map { it.name }
            .distinct()

        val namesJson = gson.toJson(allNames)
        binding.tvSyncStatus.text = "페이지에서 기프트 아이콘 주소를 스캔하는 중..."

        val js = """
            (function() {
                var targetNames = $namesJson;
                function norm(s) {
                    return (s || '').replace(/[\s·•.,:;'"!?()\[\]\-_]/g, '').toLowerCase();
                }
                var normMap = {};
                for (var i = 0; i < targetNames.length; i++) {
                    normMap[norm(targetNames[i])] = targetNames[i];
                }
                var imgs = document.querySelectorAll('img');
                var results = {};
                for (var j = 0; j < imgs.length; j++) {
                    var img = imgs[j];
                    var rawUrl = img.getAttribute('data-src') || img.currentSrc || img.src || '';
                    if (!rawUrl || rawUrl.indexOf('data:') === 0) continue;
                    if (rawUrl.indexOf('//') === 0) rawUrl = 'https:' + rawUrl;
                    if (rawUrl.indexOf('i.namu.wiki') === -1) continue;

                    var alt = img.getAttribute('alt') || '';
                    var cleanAlt = alt.replace(/\.(png|webp|jpg|jpeg)$/i, '')
                        .replace(/^림버스\s*컴퍼니[\s_]*/i, '')
                        .replace(/^림버스[\s_]*/i, '');
                    var nAlt = norm(cleanAlt);

                    var matched = normMap[nAlt];
                    if (!matched && img.parentElement) {
                        var parentText = norm(img.parentElement.innerText || '');
                        for (var k in normMap) {
                            if (k.length >= 2 && (nAlt.indexOf(k) !== -1 || parentText === k)) {
                                matched = normMap[k];
                                break;
                            }
                        }
                    }
                    if (matched && !results[matched]) {
                        results[matched] = rawUrl;
                    }
                }
                var list = [];
                for (var name in results) {
                    list.push({ name: name, url: results[name] });
                }
                NamuBridge.onIconsFound(JSON.stringify(list));
            })();
        """.trimIndent()

        binding.webViewNamu.evaluateJavascript(js, null)
    }

    private inner class NamuBridge {
        @JavascriptInterface
        fun onIconsFound(json: String) {
            uiScope.launch {
                val listType = object : TypeToken<List<FoundIcon>>() {}.type
                val found: List<FoundIcon> = runCatching {
                    gson.fromJson<List<FoundIcon>>(json, listType)
                }.getOrDefault(emptyList())

                if (found.isEmpty()) {
                    binding.tvSyncStatus.text =
                        "아이콘을 찾지 못했습니다. Cloudflare 확인을 통과하고 문서가 다 열린 뒤 다시 눌러주세요."
                    return@launch
                }

                downloadAllIcons(found)
            }
        }
    }

    private suspend fun downloadAllIcons(items: List<FoundIcon>) {
        isDownloading = true
        binding.btnExtractIcons.isEnabled = false
        binding.progressSync.max = items.size
        binding.progressSync.progress = 0

        val iconsDir = repository.iconsDir
        if (!iconsDir.exists()) iconsDir.mkdirs()

        val cookieHeader = CookieManager.getInstance().getCookie(NAMU_GIFT_URL).orEmpty()
        var savedCount = 0
        var skippedCount = 0
        var failedCount = 0

        withContext(Dispatchers.IO) {
            items.forEachIndexed { index, item ->
                val safeName = item.name.replace(Regex("""[\\/:*?"<>|]"""), "_")
                val outFile = File(iconsDir, "$safeName.png")
                if (outFile.exists() && outFile.length() > 100) {
                    skippedCount++
                } else {
                    val ok = downloadAndSaveAsPng(item.url, outFile, cookieHeader)
                    if (ok) savedCount++ else failedCount++
                }

                withContext(Dispatchers.Main) {
                    binding.progressSync.progress = index + 1
                    binding.tvSyncStatus.text =
                        "아이콘 저장 중: ${index + 1}/${items.size} (신규 $savedCount · 기존 $skippedCount · 실패 $failedCount)"
                }
            }
        }

        repository.reload()
        startService(
            Intent(this, OverlayCaptureService::class.java)
                .setAction(OverlayCaptureService.ACTION_RELOAD_DATA)
        )

        isDownloading = false
        binding.btnExtractIcons.isEnabled = true
        binding.tvSyncStatus.text =
            "완료! 총 ${savedCount + skippedCount}개 아이콘 준비됨 (신규 $savedCount · 기존 $skippedCount · 실패 $failedCount)"
        Toast.makeText(this, "아이콘 저장 완료 (${savedCount + skippedCount}개)", Toast.LENGTH_SHORT).show()
    }

    private fun downloadAndSaveAsPng(imageUrl: String, outFile: File, cookie: String): Boolean {
        return runCatching {
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", webViewUserAgent.ifBlank { "Mozilla/5.0" })
                setRequestProperty("Referer", "https://namu.wiki/")
                if (cookie.isNotBlank()) {
                    setRequestProperty("Cookie", cookie)
                }
            }
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
                val bytes = conn.inputStream.use { it.readBytes() }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
                try {
                    FileOutputStream(outFile).use { fos ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                } finally {
                    bmp.recycle()
                }
                true
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    override fun onDestroy() {
        uiScope.cancel()
        binding.webViewNamu.destroy()
        super.onDestroy()
    }
}
