package com.limbus.giftoverlay.data

import com.google.gson.Gson
import com.limbus.giftoverlay.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub 와 주고받는 것: 데이터·이미지 받기, 최신 릴리스 확인, APK 받기.
 * 주소는 이 저장소의 github.com·githubusercontent.com 만 허용하고 크기 상한을 둔다.
 */
object GitHubClient {
    private val REPO: String = BuildConfig.GITHUB_REPO.ifBlank { "dbsyhz/Geodeonbar" }
    val RAW_BASE_MAIN = "https://raw.githubusercontent.com/$REPO/main/app/src/main/assets/LimbusOverlay"
    val RAW_BASE_MASTER = "https://raw.githubusercontent.com/$REPO/master/app/src/main/assets/LimbusOverlay"
    val RAW_BASES = listOf(RAW_BASE_MAIN, RAW_BASE_MASTER)
    private val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    private val ALLOWED_APK_PREFIX = "https://github.com/$REPO/releases/download/"
    private const val MAX_JSON_BYTES = 5L * 1024L * 1024L
    private const val MAX_IMAGE_BYTES = 5L * 1024L * 1024L
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L

    private val gson = Gson()

    private data class GitHubAsset(
        val name: String? = null,
        val browser_download_url: String? = null
    )

    private data class GitHubReleaseResponse(
        val tag_name: String? = null,
        val name: String? = null,
        val body: String? = null,
        val html_url: String? = null,
        val assets: List<GitHubAsset>? = null
    )

    /** GitHub Releases 최신 태그가 지금 버전보다 높으면 업데이트 정보를 돌려준다. */
    fun checkLatestRelease(currentVersionName: String): PackRepository.ReleaseInfo? {
        val raw = runCatching {
            val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Geodeonbar-Android/$currentVersionName")
            }
            try {
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    readBoundedUtf8(conn, MAX_JSON_BYTES)
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull() ?: return null

        val parsed = runCatching { gson.fromJson(raw, GitHubReleaseResponse::class.java) }.getOrNull() ?: return null
        val tag = parsed.tag_name?.trim().orEmpty()
        val url = parsed.html_url?.trim().orEmpty()
        if (tag.isBlank() || !url.startsWith("https://github.com/$REPO/")) return null

        val apkUrl = parsed.assets
            ?.firstOrNull { asset ->
                val n = asset.name.orEmpty().lowercase()
                val dl = asset.browser_download_url.orEmpty().trim()
                n.endsWith(".apk") && dl.startsWith(ALLOWED_APK_PREFIX)
            }
            ?.browser_download_url
            ?.trim()

        return if (isNewerVersion(tag, currentVersionName)) {
            PackRepository.ReleaseInfo(
                tagName = tag,
                title = parsed.name?.ifBlank { tag } ?: tag,
                body = parsed.body?.trim().orEmpty(),
                htmlUrl = url,
                apkDownloadUrl = apkUrl
            )
        } else {
            null
        }
    }

    private fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        fun parseParts(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V")
                .split(Regex("[^0-9]+"))
                .filter { it.isNotEmpty() }
                .mapNotNull { it.toIntOrNull() }
        val r = parseParts(remoteTag)
        val c = parseParts(currentVersion)
        if (r.isEmpty()) return false
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun isAllowedGitHubUrl(url: URL): Boolean {
        if (!url.protocol.equals("https", ignoreCase = true)) return false
        val host = url.host.lowercase()
        return host == "github.com" ||
            host == "api.github.com" ||
            host == "raw.githubusercontent.com" ||
            host.endsWith(".github.com") ||
            host.endsWith(".githubusercontent.com")
    }

    private fun readBoundedUtf8(conn: HttpURLConnection, maxBytes: Long): String? {
        if (!isAllowedGitHubUrl(conn.url)) return null
        val contentLen = conn.contentLengthLong
        if (contentLen > maxBytes) return null
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        conn.inputStream.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun fetchRemotePacksJson(): Pair<String, String>? {
        for (base in RAW_BASES) {
            val raw = fetchRemoteText(base, "packs.json")
            if (!raw.isNullOrBlank()) return base to raw
        }
        return null
    }

    fun fetchRemoteText(base: String, name: String): String? {
        val raw = runCatching {
            val conn = (URL("$base/$name").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    readBoundedUtf8(conn, MAX_JSON_BYTES)
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
        return raw?.takeIf { it.isNotBlank() }
    }

    fun downloadBinary(urlStr: String, outFile: File): Boolean {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 8000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
                if (!isAllowedGitHubUrl(conn.url)) return false
                if (conn.contentLengthLong > MAX_IMAGE_BYTES) return false
                outFile.parentFile?.mkdirs()
                val tmp = File.createTempFile("dl_", ".tmp", outFile.parentFile)
                try {
                    var total = 0L
                    val buf = ByteArray(8192)
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { output ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_IMAGE_BYTES) {
                                    tmp.delete()
                                    return false
                                }
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    if (tmp.length() > 100) {
                        if (outFile.exists()) outFile.delete()
                        tmp.renameTo(outFile)
                    } else {
                        tmp.delete()
                        false
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    false
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    fun downloadApk(urlStr: String, outFile: File, onProgress: (Int) -> Unit): Boolean {
        if (!urlStr.startsWith(ALLOWED_APK_PREFIX)) return false
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Geodeonbar-Android")
            }
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
                if (!isAllowedGitHubUrl(conn.url)) return false
                val total = conn.contentLengthLong
                if (total > MAX_APK_BYTES) return false
                outFile.parentFile?.mkdirs()
                val tmp = File.createTempFile("apk_", ".tmp", outFile.parentFile)
                var downloaded = 0L
                var lastPct = -1
                try {
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(16384)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) {
                                    tmp.delete()
                                    return false
                                }
                                output.write(buf, 0, read)
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                    }
                    if (tmp.length() > 100_000) {
                        if (outFile.exists()) outFile.delete()
                        tmp.renameTo(outFile)
                    } else {
                        tmp.delete()
                        false
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    false
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }
}
