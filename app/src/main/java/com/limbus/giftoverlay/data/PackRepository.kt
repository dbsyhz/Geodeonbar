package com.limbus.giftoverlay.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.limbus.giftoverlay.BuildConfig
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.ObservationConfig
import com.limbus.giftoverlay.model.ObservationGift
import com.limbus.giftoverlay.model.PackConfig
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.PackData
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 외부 사용자 폴더(Android/data/com.limbus.giftoverlay/files/LimbusOverlay/)에서
 * packs.json과 icons 폴더의 PNG 이미지를 불러옵니다.
 * 게임 패치 시 앱을 재빌드하지 않고 파일만 수정·추가하면 즉시 반영됩니다.
 */
class PackRepository(private val context: Context) {

    companion object {
        private val REPO: String = BuildConfig.GITHUB_REPO.ifBlank { "dbsyhz/Geodeonbar" }
        private val GITHUB_RAW_BASE_MAIN =
            "https://raw.githubusercontent.com/$REPO/main/app/src/main/assets/LimbusOverlay"
        private val GITHUB_RAW_BASE_MASTER =
            "https://raw.githubusercontent.com/$REPO/master/app/src/main/assets/LimbusOverlay"
        private val GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/$REPO/releases/latest"
        private val ALLOWED_APK_PREFIX =
            "https://github.com/$REPO/releases/download/"
        private const val MAX_JSON_BYTES = 5L * 1024L * 1024L
        private const val OBSERVATION_JSON = "observation.json"
        /** 이름 비교에서 빼는 글자: 한글·영문·숫자 말고 전부 */
        private val NON_NAME_CHARS = Regex("[^가-힣A-Za-z0-9]")
        /** 이미지 해시 목록. scripts/build_asset_hashes.py 가 만든다. */
        private const val ASSET_HASHES_JSON = "asset_hashes.json"
        /** 기기 쪽 이미지 해시를 다시 계산하지 않으려고 적어 두는 파일 */
        private const val HASH_CACHE_NAME = "asset_hash_cache.json"
        /** SHA-256 앞 몇 글자를 쓰는지. build_asset_hashes.py 와 같아야 한다. */
        private const val HASH_HEX_LEN = 16
        private const val MAX_IMAGE_BYTES = 5L * 1024L * 1024L
        private const val MAX_APK_BYTES = 100L * 1024L * 1024L

        /** 표시용 기프트 아이콘 캐시 예산 (KB) */
        private const val ICON_CACHE_KB = 6 * 1024
        /** 팩 커버 캐시 예산 (KB). 위저드 그리드가 120장을 훑으므로 상한이 필요하다. */
        private const val PACK_IMAGE_CACHE_KB = 12 * 1024

        /** 아이콘 매칭용 특징 벡터 파일 캐시 */
        private const val FEATURE_CACHE_NAME = "icon_features.bin"
        private const val FEATURE_CACHE_MAGIC = 0x47444246 // "GDBF"
        private const val FEATURE_SPATIAL_LEN = 64 * 3
        private const val FEATURE_HIST_LEN = 64
    }

    data class SyncResult(
        val updated: Boolean,
        val version: Int,
        val packCount: Int,
        val downloadedIcons: Int
    )

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val body: String,
        val htmlUrl: String,
        val apkDownloadUrl: String? = null
    )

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

    private val gson = Gson()
    private var config: PackConfig = PackConfig()
    // 상한 없는 Map 이었던 탓에 기프트 아이콘 200개(11.2MB) · 팩 커버 120개(32.5MB)가
    // 그대로 쌓일 수 있었다. 바이트 예산 LruCache 로 바꿔 상한을 보장한다.
    // 제거된 비트맵은 뷰가 아직 참조할 수 있으므로 recycle 하지 않고 GC 에 맡긴다.
    private val iconCache = object : LruCache<String, Bitmap>(ICON_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val packImageCache = object : LruCache<String, Bitmap>(PACK_IMAGE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val failedPackRemote: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val failedGiftRemote: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private data class IconFeature(val spatial: FloatArray, val hist: FloatArray)
    private var iconVectorCache: List<Pair<GiftData, IconFeature>>? = null

    private val dataDir: File
        get() = File(context.getExternalFilesDir(null), "LimbusOverlay")

    private val iconsDir: File
        get() = File(dataDir, "icons")

    private val packIconsDir: File
        get() = File(dataDir, "pack_icons")

    private val jsonFile: File
        get() = File(dataDir, "packs.json")

    private val observationFile: File
        get() = File(dataDir, OBSERVATION_JSON)

    private var observation: ObservationConfig = ObservationConfig()
    private var observationById: Map<String, ObservationGift> = emptyMap()

    /**
     * 원격 packs.json의 상대 경로가 LimbusOverlay 폴더 바깥(../ 등)으로 벗어나지 않도록 검증합니다.
     */
    private fun safeDataFile(relPath: String): File? {
        if (relPath.isBlank() || relPath.contains("..")) return null
        return runCatching {
            val baseCanon = dataDir.canonicalPath
            val target = File(dataDir, relPath).canonicalFile
            if (target.path.startsWith(baseCanon + File.separator)) target else null
        }.getOrNull()
    }

    fun ensureDefaultFilesAndLoad(): PackConfig {
        if (!dataDir.exists()) dataDir.mkdirs()
        if (!iconsDir.exists()) iconsDir.mkdirs()
        if (!packIconsDir.exists()) packIconsDir.mkdirs()

        val assetRaw = runCatching {
            context.assets.open("LimbusOverlay/packs.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
        val assetVersion = runCatching { gson.fromJson(assetRaw, PackConfig::class.java)?.version ?: 0 }.getOrDefault(0)
        val localVersion = if (jsonFile.exists()) {
            runCatching { gson.fromJson(jsonFile.readText(Charsets.UTF_8), PackConfig::class.java)?.version ?: 0 }.getOrDefault(0)
        } else {
            -1
        }
        if (assetRaw.isNotBlank() && (!jsonFile.exists() || assetVersion > localVersion)) {
            jsonFile.writeText(assetRaw, Charsets.UTF_8)
        }
        copyAssetIfNewer(OBSERVATION_JSON, observationFile)
        return reload()
    }

    /** 앱에 든 파일이 기기에 받아 둔 것보다 새것이면 덮어쓴다. */
    private fun copyAssetIfNewer(assetName: String, target: File) {
        val assetRaw = runCatching {
            context.assets.open("LimbusOverlay/$assetName").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
        if (assetRaw.isBlank()) return
        if (!target.exists() || versionOf(assetRaw) > versionOf(target.readText(Charsets.UTF_8))) {
            target.writeText(assetRaw, Charsets.UTF_8)
        }
    }

    private fun versionOf(raw: String): Int = runCatching {
        JsonParser.parseString(raw).asJsonObject.get("version")?.asInt ?: 0
    }.getOrDefault(0)

    private fun loadObservation() {
        val raw = runCatching { observationFile.readText(Charsets.UTF_8) }.getOrDefault("")
        observation = runCatching { gson.fromJson(raw, ObservationConfig::class.java) }
            .getOrNull() ?: ObservationConfig()
        observationById = observation.gifts.associateBy { it.id }
    }

    fun getObservation(): ObservationConfig = observation

    fun getObservationGift(id: String): ObservationGift? = observationById[id]

    fun reload(): PackConfig {
        iconCache.evictAll()
        packImageCache.evictAll()
        failedPackRemote.clear()
        failedGiftRemote.clear()
        iconVectorCache = null
        val raw = runCatching { jsonFile.readText(Charsets.UTF_8) }.getOrDefault("")
        config = runCatching { gson.fromJson(raw, PackConfig::class.java) }
            .getOrNull() ?: PackConfig()
        loadObservation()
        return config
    }

    fun getAllPacks(): List<PackData> = config.packs

    /**
     * GitHub 저장소(dbsyhz/Geodeonbar)에서 최신 packs.json 버전을 확인하고,
     * 새 버전이 있거나 누락된 아이콘이 있으면 백그라운드에서 자동 반영합니다.
     */
    fun syncFromGitHub(): SyncResult {
        val (baseUrl, remoteRaw) = fetchRemotePacksJson()
            ?: return SyncResult(false, config.version, config.packs.size, 0)
        val remoteConfig = runCatching { gson.fromJson(remoteRaw, PackConfig::class.java) }.getOrNull()
            ?: return SyncResult(false, config.version, config.packs.size, 0)
        if (remoteConfig.packs.isEmpty()) {
            return SyncResult(false, config.version, config.packs.size, 0)
        }

        val isNewer = remoteConfig.version > config.version
        if (isNewer) {
            if (!dataDir.exists()) dataDir.mkdirs()
            jsonFile.writeText(remoteRaw, Charsets.UTF_8)
        }

        // 누락된 기프트 아이콘만 선택적으로 다운로드
        if (!iconsDir.exists()) iconsDir.mkdirs()
        if (!packIconsDir.exists()) packIconsDir.mkdirs()
        var downloadedIcons = 0
        val bundledIcons = runCatching {
            context.assets.list("LimbusOverlay/icons")?.toSet().orEmpty()
        }.getOrDefault(emptySet())

        val seenIcons = mutableSetOf<String>()
        for (pack in remoteConfig.packs) {
            for (gift in pack.gifts) {
                val rel = gift.icon.orEmpty()
                if (rel.isBlank() || !seenIcons.add(rel)) continue
                val fileName = File(rel).name
                val localFile = safeDataFile(rel) ?: continue
                if (localFile.exists() || bundledIcons.contains(fileName)) continue
                val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
                val iconUrl = "$baseUrl/icons/$encodedName"
                if (downloadBinary(iconUrl, localFile)) {
                    downloadedIcons++
                }
            }
        }


        // 누락된 테마팩 커버 이미지도 선택적으로 다운로드 (저장소에 아직 폴더가 없으면 3회 연속 실패 시 빠르게 중단)
        val bundledPackIcons = runCatching {
            context.assets.list("LimbusOverlay/pack_icons")?.toSet().orEmpty()
        }.getOrDefault(emptySet())
        var consecutivePackMiss = 0
        for (pack in remoteConfig.packs) {
            if (consecutivePackMiss >= 3) break
            val rel = pack.packImage.orEmpty().ifBlank { "pack_icons/${safeFileName(pack.packName)}.png" }
            val fileName = File(rel).name
            val localFile = safeDataFile(rel) ?: continue
            if (localFile.exists() || bundledPackIcons.contains(fileName)) continue
            val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
            val packUrl = "$baseUrl/pack_icons/$encodedName"
            if (downloadBinary(packUrl, localFile)) {
                downloadedIcons++
                consecutivePackMiss = 0
            } else {
                consecutivePackMiss++
            }
        }

        // 이름은 그대로인데 그림만 바뀐 파일. 위 두 단계는 파일이 있으면 건너뛰므로
        // 해시 목록과 비교해 다른 것만 다시 받는다.
        downloadedIcons += refreshChangedImages(baseUrl)

        // 관측 기프트 목록. 아이콘은 고르는 화면에서 보일 때 받는다.
        val observationUpdated = fetchRemoteText(baseUrl, OBSERVATION_JSON)?.let { raw ->
            val remote = runCatching { gson.fromJson(raw, ObservationConfig::class.java) }.getOrNull()
            if (remote != null && remote.gifts.isNotEmpty() && remote.version > observation.version) {
                if (!dataDir.exists()) dataDir.mkdirs()
                observationFile.writeText(raw, Charsets.UTF_8)
                true
            } else false
        } ?: false

        if (isNewer || downloadedIcons > 0 || observationUpdated) {
            reload()
            return SyncResult(true, config.version, config.packs.size, downloadedIcons)
        }
        return SyncResult(false, config.version, config.packs.size, 0)
    }

    /**
     * 기기에 있는 아이콘·팩 이미지 중 저장소와 그림이 달라진 것을 다시 받는다.
     *
     * 저장소의 asset_hashes.json 과 기기 파일의 해시를 비교한다. 기기에 받아 둔
     * 파일이 없으면 APK 에 든 파일과 비교한다. 둘 다 없는 파일은 여기서 받지
     * 않는다(처음 받는 건 위의 누락 단계와 화면에서 필요할 때 받는 경로가 맡는다).
     * 해시는 파일 크기·수정 시각과 함께 적어 두고, 둘이 같으면 다시 계산하지 않는다.
     */
    private fun refreshChangedImages(baseUrl: String): Int {
        val raw = fetchRemoteText(baseUrl, ASSET_HASHES_JSON) ?: return 0
        val expected: Map<String, String> = runCatching {
            JsonParser.parseString(raw).asJsonObject.getAsJsonObject("files")
                .entrySet().associate { (k, v) -> k to v.asString.lowercase() }
        }.getOrNull() ?: return 0
        if (expected.isEmpty()) return 0

        val bundled = mapOf(
            "icons" to runCatching { context.assets.list("LimbusOverlay/icons")?.toSet() }.getOrNull().orEmpty(),
            "pack_icons" to runCatching { context.assets.list("LimbusOverlay/pack_icons")?.toSet() }.getOrNull().orEmpty()
        )
        val apkStamp = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val cache = readHashCache()
        var cacheDirty = false
        var changed = 0

        for ((rel, want) in expected) {
            val folder = rel.substringBefore('/', "")
            if (folder != "icons" && folder != "pack_icons") continue
            val fileName = rel.substringAfter('/')
            if (fileName.isBlank() || fileName.contains('/')) continue
            val localFile = safeDataFile(rel) ?: continue

            val have: String = if (localFile.exists()) {
                val stamp = "${localFile.length()}:${localFile.lastModified()}"
                val hit = cache[rel]?.takeIf { it.substringBeforeLast(':') == stamp }?.substringAfterLast(':')
                hit ?: (hashOfFile(localFile) ?: continue).also {
                    cache[rel] = "$stamp:$it"
                    cacheDirty = true
                }
            } else if (bundled[folder]?.contains(fileName) == true) {
                val key = "apk/$rel"
                val hit = cache[key]?.takeIf { it.substringBeforeLast(':') == apkStamp.toString() }?.substringAfterLast(':')
                hit ?: (hashOfAsset("LimbusOverlay/$rel") ?: continue).also {
                    cache[key] = "$apkStamp:$it"
                    cacheDirty = true
                }
            } else {
                continue
            }
            if (have == want) continue

            val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
            if (downloadBinary("$baseUrl/$folder/$encodedName", localFile)) {
                changed++
                hashOfFile(localFile)?.let {
                    cache[rel] = "${localFile.length()}:${localFile.lastModified()}:$it"
                    cacheDirty = true
                }
            }
        }

        if (cacheDirty) writeHashCache(cache)
        if (changed > 0) {
            // 대조용 특징 벡터는 팩 version 이 같으면 그대로 쓰므로, 그림이 바뀌면 버린다.
            featureCacheFile().delete()
            iconVectorCache = null
        }
        return changed
    }

    private fun hashHex(input: java.io.InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(HASH_HEX_LEN)
    }

    private fun hashOfFile(file: File): String? =
        runCatching { file.inputStream().buffered().use { hashHex(it) } }.getOrNull()

    private fun hashOfAsset(assetPath: String): String? =
        runCatching { context.assets.open(assetPath).use { hashHex(it) } }.getOrNull()

    private fun hashCacheFile(): File = File(dataDir, HASH_CACHE_NAME)

    private fun readHashCache(): MutableMap<String, String> = runCatching {
        val f = hashCacheFile()
        if (!f.exists()) return@runCatching null
        JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonObject.entrySet()
            .associateTo(HashMap()) { (k, v) -> k to v.asString }
    }.getOrNull() ?: HashMap()

    private fun writeHashCache(cache: Map<String, String>) {
        runCatching {
            if (!dataDir.exists()) dataDir.mkdirs()
            val tmp = File.createTempFile("hash_", ".tmp", dataDir)
            tmp.writeText(gson.toJson(cache), Charsets.UTF_8)
            val target = hashCacheFile()
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    /**
     * GitHub Releases 최신 태그를 확인해 현재 설치 버전보다 높으면 업데이트 정보를 반환합니다.
     */
    fun checkLatestRelease(currentVersionName: String): ReleaseInfo? {
        val raw = runCatching {
            val conn = (URL(GITHUB_LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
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
            ReleaseInfo(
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

    private fun fetchRemotePacksJson(): Pair<String, String>? {
        for (base in listOf(GITHUB_RAW_BASE_MAIN, GITHUB_RAW_BASE_MASTER)) {
            val raw = fetchRemoteText(base, "packs.json")
            if (!raw.isNullOrBlank()) return base to raw
        }
        return null
    }

    private fun fetchRemoteText(base: String, name: String): String? {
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

    private fun downloadBinary(urlStr: String, outFile: File): Boolean {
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

    fun getPackById(packId: String?): PackData? =
        config.packs.firstOrNull { it.packId == packId }

    /**
     * 그 기프트를 주는 팩. 테마팩 한정 기프트는 자기 팩에서만 나오므로,
     * 어느 층에 적어야 하는지를 이걸로 되짚을 수 있다.
     */
    /**
     * 이 기프트가 들어 있는 팩들. 원본과 복각처럼 여러 팩이 같은 기프트를 갖는다.
     * 데이터를 다시 읽으면(config 교체) 새로 만든다.
     */
    fun getPackIdsOfGift(giftId: String): Set<String> = giftOwners()[giftId].orEmpty()

    @Volatile private var giftOwnersCache: Pair<PackConfig, Map<String, Set<String>>>? = null

    private fun giftOwners(): Map<String, Set<String>> {
        val cfg = config
        giftOwnersCache?.let { (c, m) -> if (c === cfg) return m }
        val m = HashMap<String, MutableSet<String>>()
        for (pack in cfg.packs) {
            for (gift in pack.gifts) m.getOrPut(gift.id) { linkedSetOf() }.add(pack.packId)
        }
        giftOwnersCache = cfg to m
        return m
    }

    fun loadGiftIcon(gift: GiftData): Bitmap? {
        val rel = gift.icon.orEmpty()
        if (rel.isBlank()) return null
        iconCache.get(rel)?.let { return it }

        val file = safeDataFile(rel)
        val bmp = if (file != null && file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)
        } else {
            runCatching {
                context.assets.open("LimbusOverlay/$rel").use {
                    BitmapFactory.decodeStream(it)
                }
            }.getOrNull()
        }
        if (bmp != null) iconCache.put(rel, bmp)
        return bmp
    }

    private fun safeFileName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()

    fun loadPackImage(pack: PackData): Bitmap? {
        packImageCache.get(pack.packId)?.let { return it }

        val baseName = safeFileName(pack.packName)
        val candidates = buildList {
            val customImg = pack.packImage.orEmpty()
            if (customImg.isNotBlank()) add(customImg)
            add("pack_icons/$baseName.png")
            add("pack_icons/$baseName.webp")
            add("pack_icons/$baseName.jpg")
        }.distinct()

        var bmp: Bitmap? = null
        for (rel in candidates) {
            val file = safeDataFile(rel)
            if (file != null && file.exists()) {
                bmp = decodeSampledFile(file, 320, 440)
                if (bmp != null) break
            }
            bmp = decodeSampledAsset("LimbusOverlay/$rel", 320, 440)
            if (bmp != null) break
        }
        if (bmp != null) packImageCache.put(pack.packId, bmp)
        return bmp
    }

    /**
     * 로컬 캐시에 없으면 GitHub 저장소(dbsyhz/Geodeonbar)에서 즉시 받아 로컬에 캐싱한 뒤 반환합니다. (IO 스레드 전용)
     */
    fun loadGiftIconRemoteOrCache(gift: GiftData): Bitmap? {
        loadGiftIcon(gift)?.let { return it }
        val rel = gift.icon.orEmpty().ifBlank { "icons/${safeFileName(gift.name)}.png" }
        if (failedGiftRemote.contains(rel)) return null

        val fileName = File(rel).name
        val localFile = safeDataFile(rel) ?: return null
        val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        for (base in listOf(GITHUB_RAW_BASE_MAIN, GITHUB_RAW_BASE_MASTER)) {
            if (downloadBinary("$base/icons/$encodedName", localFile)) {
                iconCache.remove(rel)
                return loadGiftIcon(gift)
            }
        }
        failedGiftRemote.add(rel)
        return null
    }

    /**
     * 팩 커버 이미지를 로컬 캐시에서 찾고, 없으면 GitHub 저장소에서 직접 다운로드해 캐싱한 뒤 반환합니다. (IO 스레드 전용)
     */
    fun loadPackImageRemoteOrCache(pack: PackData): Bitmap? {
        loadPackImage(pack)?.let { return it }
        if (failedPackRemote.contains(pack.packId)) return null

        val baseName = safeFileName(pack.packName)
        val candidateNames = buildList {
            val custom = pack.packImage.orEmpty()
            if (custom.isNotBlank()) add(File(custom).name)
            add("$baseName.png")
            add("$baseName.webp")
            add("$baseName.jpg")
        }.distinct()

        for (fileName in candidateNames) {
            val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
            val localFile = safeDataFile("pack_icons/$fileName") ?: continue
            val bases = listOf(GITHUB_RAW_BASE_MAIN, GITHUB_RAW_BASE_MASTER)
            if (bases.any { base -> downloadBinary("$base/pack_icons/$encodedName", localFile) }) {
                packImageCache.remove(pack.packId)
                return loadPackImage(pack)
            }
        }
        failedPackRemote.add(pack.packId)
        return null
    }


    private fun decodeSampledFile(file: File, reqW: Int, reqH: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    private fun decodeSampledAsset(assetPath: String, reqW: Int, reqH: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, bounds) }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
            }
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    private fun calcSampleSize(w: Int, h: Int, reqW: Int, reqH: Int): Int {
        var inSample = 1
        if (h > reqH || w > reqW) {
            val halfH = h / 2
            val halfW = w / 2
            while ((halfH / inSample) >= reqH && (halfW / inSample) >= reqW) {
                inSample *= 2
            }
        }
        return inSample
    }


    /**
     * OCR 결과 문자열에서 가장 유사한 테마팩을 찾습니다. (띄어쓰기·특수문자·미세 오타 허용)
     */
    /**
     * OCR 문자열에서 테마팩을 찾는다.
     *
     * [floor] 를 주면 그 층에 나올 수 있는 팩만 후보로 본다. packs.json 이
     * 팩마다 등장 가능한 층을 들고 있다. 예를 들어 '한 봄 밤의 꿈 2' 는
     * 11~15 층 전용이라 1 층에서는 나올 수 없는데, 층을 안 보고 글자만
     * 맞추다 보니 1 층 기록에 그 팩이 박히는 일이 있었다.
     *
     * 그 층에 가능한 팩이 하나도 없으면(데이터가 비었거나 층을 모르면)
     * 전체에서 찾는다.
     */
    /** 그 난이도에서 이 팩이 나올 수 있는 층. 난이도를 모르면 합집합. */
    fun floorsOf(pack: PackData, difficulty: Difficulty): List<Int> = when (difficulty) {
        Difficulty.NORMAL -> pack.floorsNormal.ifEmpty { pack.floors }
        Difficulty.HARD -> pack.floorsHard.ifEmpty { pack.floors }
        Difficulty.UNKNOWN -> pack.floors
    }

    fun canAppearOn(pack: PackData, floor: Int, difficulty: Difficulty): Boolean {
        val fl = floorsOf(pack, difficulty)
        return fl.isEmpty() || floor in fl
    }

    /**
     * 이 층에서 이 팩을 만났다는 것이 어느 난이도를 가리키는지.
     * 한쪽에서만 나올 수 있으면 그쪽, 아니면 UNKNOWN.
     */
    fun difficultyHint(pack: PackData, floor: Int): Difficulty {
        val n = pack.floorsNormal
        val h = pack.floorsHard
        if (n.isEmpty() && h.isEmpty()) return Difficulty.UNKNOWN
        val inN = n.isNotEmpty() && floor in n
        val inH = h.isNotEmpty() && floor in h
        return when {
            inN && !inH -> Difficulty.NORMAL
            inH && !inN -> Difficulty.HARD
            else -> Difficulty.UNKNOWN
        }
    }

    fun matchPackFromOcr(
        ocrText: String,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): PackData? {
        val pool = if (floor != null) {
            config.packs.filter { it.floors.isEmpty() || floor in it.floors }
        } else {
            config.packs
        }
        return matchPackIn(if (pool.isEmpty()) config.packs else pool, ocrText)
    }

    private fun matchPackIn(packs: List<PackData>, ocrText: String): PackData? {
        val cleaned = ocrText.replace(Regex("""\d{1,2}\s*층\s*탐사\s*중?"""), "")
        val lines = (ocrText.lines() + cleaned.lines())
            .map { normalize(it) }
            .filter { it.length >= 2 }
            .distinct()
        if (lines.isEmpty()) return null

        var bestExactPack: PackData? = null
        var bestExactLen = 0
        var bestFuzzyPack: PackData? = null
        var bestScore = Int.MAX_VALUE

        for (pack in packs) {
            val candidates = (listOf(pack.packName) + pack.aliases).map { normalize(it) }
            for (cand in candidates) {
                if (cand.isEmpty()) continue
                for (line in lines) {
                    if (line.contains(cand) || (cand.contains(line) && line.length >= cand.length - 1)) {
                        if (cand.length > bestExactLen) {
                            bestExactLen = cand.length
                            bestExactPack = pack
                        }
                    }
                    val dist = levenshtein(line, cand)
                    val maxAllowed = if (cand.length <= 4) 1 else 2
                    if (dist <= maxAllowed && dist < bestScore) {
                        bestScore = dist
                        bestFuzzyPack = pack
                    }
                }
            }
        }
        return bestExactPack ?: bestFuzzyPack
    }

    /**
     * OCR 결과 문자열에서 가장 유사한 에고기프트를 찾습니다.
     */
    /**
     * OCR 문자열에서 가장 유사한 에고기프트를 찾는다.
     *
     * [preferPackId] 를 주면 그 팩의 기프트부터 본다. 획득 팝업은 지금 층의
     * 팩에서 나오므로, 후보가 200개에서 대여섯 개로 줄어든다. 글자가 조금
     * 깨져도 비슷한 이름끼리 헷갈릴 일이 그만큼 적다. 그 팩에서 못 찾으면
     * 전체에서 다시 찾는다. 상점의 통상 기프트처럼 팩 밖에서 오는 경우가
     * 있어 여기서 끊지는 않는다.
     */
    fun matchGiftFromOcr(
        ocrText: String,
        preferPackId: String? = null,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        if (preferPackId != null) {
            val pack = config.packs.firstOrNull { it.packId == preferPackId }
            if (pack != null) {
                matchGiftIn(listOf(pack), ocrText)?.let { return it }
            }
        }
        // 층을 알면 그 층에 나올 수 있는 팩의 기프트만 본다. 1 층이면 265 개가
        // 10 개로 줄어 엉뚱한 이름에 걸릴 여지 자체가 없어진다. 층을 아는데도
        // 거기서 못 나오는 것이 걸렸다면 그것은 오독이므로 전체는 보지 않는다.
        val pool = giftPoolForFloor(floor, difficulty = difficulty)
        if (pool != null) return matchGiftIn(pool, ocrText)
        return matchGiftIn(config.packs, ocrText)
    }

    /**
     * 그 층에 나올 수 있는 팩들. 층을 모르거나 걸러지지 않으면 null.
     *
     * upTo 를 주면 '1 층부터 그 층까지' 중 어디서든 나올 수 있는 팩을 모은다.
     * 보유 목록에는 지나온 층의 기프트가 함께 들어 있어 지금 층만으로는
     * 좁힐 수 없기 때문이다. 3 층이면 265 개가 60 개로 줄어든다.
     */
    private fun giftPoolForFloor(
        floor: Int?,
        upTo: Boolean = false,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): List<PackData>? {
        if (floor == null) return null
        val pool = config.packs.filter { pack ->
            val fl = floorsOf(pack, difficulty)
            when {
                fl.isEmpty() -> true
                upTo -> fl.any { it <= floor }
                else -> floor in fl
            }
        }
        return pool.takeIf { it.isNotEmpty() && it.size < config.packs.size }
    }

    /** 보유 목록 전용. 지나온 층 전체에서 나올 수 있는 것만 본다. */
    fun matchGiftFromOwnedList(
        ocrText: String,
        preferPackId: String?,
        floor: Int?,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        if (preferPackId != null) {
            config.packs.firstOrNull { it.packId == preferPackId }?.let { pack ->
                matchGiftIn(listOf(pack), ocrText)?.let { return it }
            }
        }
        val pool = giftPoolForFloor(floor, upTo = true, difficulty = difficulty) ?: config.packs
        matchGiftIn(pool, ocrText)?.let { return it }
        // 관측으로 가져갔거나 앞 층에서 얻은 다른 팩 기프트는 위 후보에 없을 수 있다
        // (인식 성적표: 2층에서 '붉게 얽힌 거미집' 을 또렷이 읽고도 못 맞춤).
        // 이름판은 고른 기프트 이름만 크게 쓰여 있으므로, 전체 팩에서 글자가
        // 그대로 같을 때만 받는다. 비슷한 이름으로 잘못 맞추는 일은 없게 한다.
        val flat = ocrText.replace(NON_NAME_CHARS, "")
        if (flat.length < 2) return null
        return config.packs.asSequence().flatMap { it.gifts.asSequence() }
            .firstOrNull { it.name.replace(NON_NAME_CHARS, "") == flat }
    }

    /** 보유 목록 전용 아이콘 대조. 위와 같은 이유로 지나온 층 전체를 본다. */
    fun matchOwnedIconByFloor(
        slotBitmap: Bitmap,
        currentPackId: String?,
        floor: Int?,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        val all = getOrBuildIconVectors()
        if (currentPackId != null) {
            val packGiftIds = getPackById(currentPackId)?.gifts?.map { it.id }?.toSet()
            if (!packGiftIds.isNullOrEmpty()) {
                val narrowed = all.filter { it.first.id in packGiftIds }
                if (narrowed.isNotEmpty()) {
                    matchGiftByIcon(slotBitmap, narrowed, 0.60f, 0.08f)?.let { return it }
                }
            }
        }
        val pool = giftPoolForFloor(floor, upTo = true, difficulty = difficulty)
        if (pool != null) {
            val ids = pool.flatMap { pack -> pack.gifts.map { it.id } }.toSet()
            val narrowed = all.filter { it.first.id in ids }
            if (narrowed.isNotEmpty()) return matchGiftByIcon(slotBitmap, narrowed, 0.72f, 0.05f)
            return null
        }
        return matchGiftByIcon(slotBitmap, all, 0.72f, 0.05f)
    }

    private fun matchGiftIn(packs: List<PackData>, ocrText: String): GiftData? {
        val normFull = normalize(ocrText)
        val lines = ocrText.lines().map { normalize(it) }.filter { it.length >= 2 }
        if (normFull.length < 2) return null

        var bestGift: GiftData? = null
        var bestScore = Int.MAX_VALUE

        for (pack in packs) {
            for (gift in pack.gifts) {
                val candidates = (listOf(gift.name) + gift.aliases).map { normalize(it) }
                for (cand in candidates) {
                    if (cand.isEmpty()) continue
                    if (normFull.contains(cand)) return gift
                    // 긴 이름은 이름판에서 두 줄로 나뉜다('강제 얽힘 시권스 / 장치').
                    // 줄마다 비교하면 오독 한 글자에 남은 줄 길이까지 더해져 놓치므로
                    // 이어 붙인 글자와도 비교한다.
                    if (lines.size > 1 && cand.length >= 6) {
                        val dist = levenshtein(normFull, cand)
                        if (dist <= 2 && dist < bestScore) {
                            bestScore = dist
                            bestGift = gift
                        }
                    }
                    for (line in lines) {
                        val dist = levenshtein(line, cand)
                        val maxAllowed = if (cand.length <= 4) 1 else 2
                        if (dist <= maxAllowed && dist < bestScore) {
                            bestScore = dist
                            bestGift = gift
                        }
                    }
                }
            }
        }
        return bestGift
    }

    /**
     * 보유 E.G.O 기프트 화면의 '테마 팩 한정' 슬롯 이미지를 내장 아이콘들과 비교해 가장 일치하는 기프트를 찾습니다.
     * 투명 배경 보정 + 8x8 공간 유사도 + 64빈 색상 히스토그램 결합으로 크기·위치 오차에 강하게 매칭합니다.
     */
    /**
     * 보유 목록 칸 하나를 기프트로 알아낸다.
     *
     * 후보를 현재 테마팩으로 좁히면 비교 대상이 5개 안팎이라 어두워서 특징이
     * 약한 아이콘도 구분된다. 실측(헬스치킨, 어두운 '오염된 실과 바늘'):
     * 전체 265개 중에서는 9위 0.629 로 묻히지만, 팩 안에서는 1위 0.629 에
     * 2위와 0.110 벌어진다. 같은 칸의 다른 팩 기프트는 0.53 이하로 떨어진다.
     *
     * 현재 팩에서 못 찾으면 전체에서 더 엄격한 기준으로 한 번 더 본다.
     * 보유 목록에는 지난 층 팩의 기프트도 함께 들어 있기 때문이다.
     */
    /**
     * 칸이 비어 있는지. 디테일이 거의 없으면 아이콘이 없는 자리로 본다.
     * '통상' 구역의 점선 자리표시자도 여기에 걸린다.
     */
    fun isSlotBlank(slotBitmap: Bitmap): Boolean =
        extractCenterFeature(slotBitmap, isSlot = true) == null

    fun matchGiftByIcon(
        slotBitmap: Bitmap,
        currentPackId: String? = null,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        val all = getOrBuildIconVectors()
        if (currentPackId != null) {
            val packGiftIds = getPackById(currentPackId)?.gifts?.map { it.id }?.toSet()
            if (!packGiftIds.isNullOrEmpty()) {
                val narrowed = all.filter { it.first.id in packGiftIds }
                if (narrowed.isNotEmpty()) {
                    matchGiftByIcon(slotBitmap, narrowed, 0.60f, 0.08f)?.let { return it }
                }
            }
        }
        // 이름과 같은 이유로, 층을 알면 그 층 것만 본다.
        val floorPool = giftPoolForFloor(floor, difficulty = difficulty)
        if (floorPool != null) {
            val ids = floorPool.flatMap { pack -> pack.gifts.map { it.id } }.toSet()
            val narrowed = all.filter { it.first.id in ids }
            if (narrowed.isNotEmpty()) return matchGiftByIcon(slotBitmap, narrowed, 0.72f, 0.05f)
            return null
        }
        return matchGiftByIcon(slotBitmap, all, 0.72f, 0.05f)
    }

    /**
     * 점수가 임계값을 넘는 것만으로는 부족합니다. 8x8 특징은 거칠어서 빈 칸이나
     * 두 아이콘에 걸친 영역도 어딘가와 비슷한 점수가 나옵니다. 그래서 1등과 2등의
     * 격차(minMargin)까지 요구해, 어느 쪽인지 애매하면 등록하지 않습니다.
     */
    private fun matchGiftByIcon(
        slotBitmap: Bitmap,
        vectors: List<Pair<GiftData, IconFeature>>,
        minScore: Float,
        minMargin: Float
    ): GiftData? {
        val slotFeat = extractCenterFeature(slotBitmap, isSlot = true) ?: return null
        if (vectors.isEmpty()) return null

        var bestGift: GiftData? = null
        var bestScore = Float.NEGATIVE_INFINITY
        val scores = ArrayList<Pair<GiftData, Float>>(vectors.size)
        for ((gift, feat) in vectors) {
            var spatialDot = 0f
            for (i in slotFeat.spatial.indices) {
                spatialDot += slotFeat.spatial[i] * feat.spatial[i]
            }
            var histDot = 0f
            for (i in slotFeat.hist.indices) {
                histDot += slotFeat.hist[i] * feat.hist[i]
            }
            val score = spatialDot * 0.55f + histDot * 0.45f
            scores.add(gift to score)
            if (score > bestScore) {
                bestScore = score
                bestGift = gift
            }
        }
        val best = bestGift ?: return null
        if (bestScore < minScore) return null

        // 같은 기프트가 여러 테마팩에 들어 있다. 그 사본이 2위가 되면 격차가 0 이 되어
        // 멀쩡한 기프트가 스스로를 막는다. 2위는 '다른' 기프트 중에서 고른다.
        val secondScore = scores
            .filter { it.first.id != best.id && it.first.icon != best.icon }
            .maxOfOrNull { it.second }
        if (secondScore != null && bestScore - secondScore < minMargin) return null
        return best
    }

    /**
     * 아이콘 매칭용 특징 벡터를 확보한다.
     *
     * 예전에는 전체 기프트 아이콘(200장, 128x128)을 디코딩해 표시용 캐시에 그대로 남겨
     * 보유 목록 모달이 한 번 뜨면 11.2MB 가 영구히 올라갔다. 실제로 쓰는 건 기프트당
     * 1KB 남짓한 8x8 특징 벡터뿐이므로, 한 번 계산해 파일(약 280KB)에 저장하고
     * 이후에는 아이콘을 디코딩하지 않는다. packs.json 버전이 바뀌면 다시 만든다.
     */
    /**
     * 아이콘 대조용 특징 뱅크를 버린다.
     *
     * 뱅크는 처음 쓸 때 한 번 만들어지고 그대로 들고 있었다. 그런데 APK 에는
     * 아이콘이 들어 있지 않고(빌드가 떼어 낸다) 팩을 만날 때마다 내려받는다.
     * 그래서 앱을 켠 직후 만들어진 뱅크는 거의 비어 있고, 나중에 아이콘을
     * 받아도 뱅크는 그대로라 대조가 영영 걸리지 않았다. 새로 받았으면 버린다.
     */
    fun invalidateIconVectors() {
        iconVectorCache = null
    }

    private fun getOrBuildIconVectors(): List<Pair<GiftData, IconFeature>> {
        iconVectorCache?.let { return it }

        val giftsById = LinkedHashMap<String, GiftData>()
        for (pack in config.packs) {
            for (gift in pack.gifts) giftsById.putIfAbsent(gift.id, gift)
        }

        readFeatureCache()?.let { cached ->
            val restored = giftsById.values.mapNotNull { gift ->
                cached[gift.id]?.let { gift to it }
            }
            if (restored.size >= (giftsById.size * 0.9f).toInt() && restored.isNotEmpty()) {
                iconVectorCache = restored
                return restored
            }
        }

        val built = mutableListOf<Pair<GiftData, IconFeature>>()
        for (gift in giftsById.values) {
            // 표시용 캐시를 오염시키지 않고 디코딩한 뒤 즉시 해제한다
            val bmp = decodeGiftIconUncached(gift) ?: continue
            val feat = extractCenterFeature(bmp, isSlot = false)
            bmp.recycle()
            if (feat == null) continue
            built.add(gift to feat)
        }
        iconVectorCache = built
        runCatching { writeFeatureCache(built) }
        return built
    }

    private fun decodeGiftIconUncached(gift: GiftData): Bitmap? {
        val rel = gift.icon.orEmpty()
        if (rel.isBlank()) return null
        val file = safeDataFile(rel)
        if (file != null && file.exists()) {
            return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        }
        return runCatching {
            context.assets.open("LimbusOverlay/$rel").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun featureCacheFile(): File = File(dataDir, FEATURE_CACHE_NAME)

    private fun readFeatureCache(): Map<String, IconFeature>? = runCatching {
        val f = featureCacheFile()
        if (!f.exists()) return@runCatching null
        DataInputStream(f.inputStream().buffered()).use { input ->
            if (input.readInt() != FEATURE_CACHE_MAGIC) return@runCatching null
            if (input.readInt() != config.version) return@runCatching null
            val count = input.readInt()
            if (count <= 0 || count > 10_000) return@runCatching null
            val out = HashMap<String, IconFeature>(count * 2)
            repeat(count) {
                val id = input.readUTF()
                val spatial = FloatArray(FEATURE_SPATIAL_LEN) { input.readFloat() }
                val hist = FloatArray(FEATURE_HIST_LEN) { input.readFloat() }
                out[id] = IconFeature(spatial, hist)
            }
            out
        }
    }.getOrNull()

    private fun writeFeatureCache(entries: List<Pair<GiftData, IconFeature>>) {
        if (entries.isEmpty()) return
        if (!dataDir.exists()) dataDir.mkdirs()
        val tmp = File.createTempFile("feat_", ".tmp", dataDir)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(FEATURE_CACHE_MAGIC)
                out.writeInt(config.version)
                out.writeInt(entries.size)
                for ((gift, feat) in entries) {
                    out.writeUTF(gift.id)
                    for (v in feat.spatial) out.writeFloat(v)
                    for (v in feat.hist) out.writeFloat(v)
                }
            }
            val target = featureCacheFile()
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) tmp.delete()
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    private fun extractCenterFeature(src: Bitmap, isSlot: Boolean): IconFeature? {
        val w = src.width
        val h = src.height
        if (w < 8 || h < 8) return null

        val left = (w * if (isSlot) 0.22f else 0.10f).toInt()
        val top = (h * if (isSlot) 0.22f else 0.10f).toInt()
        val cw = (w * if (isSlot) 0.58f else 0.80f).toInt().coerceAtLeast(4)
        val ch = (h * if (isSlot) 0.58f else 0.80f).toInt().coerceAtLeast(4)
        if (left + cw > w || top + ch > h) return null

        val cropped = Bitmap.createBitmap(src, left, top, cw, ch)
        val scaled = Bitmap.createScaledBitmap(cropped, 8, 8, true)
        if (cropped !== src) cropped.recycle()

        val pixels = IntArray(64)
        scaled.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        scaled.recycle()

        val spatial = FloatArray(64 * 3)
        val hist = FloatArray(64)
        var sum = 0f
        for (i in 0 until 64) {
            val px = pixels[i]
            val a = Color.alpha(px) / 255f
            // 투명 픽셀은 인게임 슬롯의 어두운 갈색 배경(#241D1A)으로 합성
            val r = Color.red(px) * a + 36f * (1f - a)
            val g = Color.green(px) * a + 29f * (1f - a)
            val b = Color.blue(px) * a + 26f * (1f - a)

            spatial[i * 3] = r
            spatial[i * 3 + 1] = g
            spatial[i * 3 + 2] = b
            sum += r + g + b

            val maxCh = maxOf(r, g, b)
            if (maxCh > 40f) {
                val rb = (r.toInt() / 64).coerceIn(0, 3)
                val gb = (g.toInt() / 64).coerceIn(0, 3)
                val bb = (b.toInt() / 64).coerceIn(0, 3)
                hist[rb * 16 + gb * 4 + bb] += 1f
            }
        }

        val mean = sum / spatial.size
        var sqSum = 0f
        for (i in spatial.indices) {
            val d = spatial[i] - mean
            spatial[i] = d
            sqSum += d * d
        }
        val std = sqrt(sqSum / spatial.size)
        // 빈 칸, 섹션 헤더('통상'), 점선 자리표시자처럼 디테일이 적은 영역을 거른다
        if (isSlot && std < 18f) return null

        val sNorm = sqrt(sqSum)
        if (sNorm < 1e-3f) return null
        for (i in spatial.indices) spatial[i] /= sNorm

        var hSq = 0f
        for (v in hist) hSq += v * v
        val hNorm = sqrt(hSq)
        if (hNorm > 1e-3f) {
            for (i in hist.indices) hist[i] /= hNorm
        }

        return IconFeature(spatial, hist)
    }

    private fun normalize(text: String): String =
        text.replace(Regex("""[\s·•.,:;'"!?()\[\]-]"""), "").lowercase()

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
