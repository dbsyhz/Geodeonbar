package com.limbus.giftoverlay.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.limbus.giftoverlay.util.SafeFile
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * 이름은 그대로인데 그림만 바뀐 아이콘·팩 이미지를 다시 받는다.
 * 저장소의 asset_hashes.json(scripts/build_asset_hashes.py) 과 기기 파일 해시를 비교한다.
 */
class AssetHashSync(
    private val context: Context,
    private val dataDir: () -> File,
    /** LimbusOverlay 폴더 밖으로 못 나가게 검사한 경로 */
    private val safeDataFile: (String) -> File?,
    private val onImagesChanged: () -> Unit
) {
    companion object {
        private const val ASSET_HASHES_JSON = "asset_hashes.json"
        /** 기기 쪽 이미지 해시를 다시 계산하지 않으려고 적어 두는 파일 */
        private const val HASH_CACHE_NAME = "asset_hash_cache.json"
        /** SHA-256 앞 몇 글자를 쓰는지. build_asset_hashes.py 와 같아야 한다. */
        private const val HASH_HEX_LEN = 16
    }

    private val gson = Gson()

    /**
     * 기기에 있는 아이콘·팩 이미지 중 저장소와 그림이 달라진 것을 다시 받는다.
     *
     * 저장소의 asset_hashes.json 과 기기 파일의 해시를 비교한다. 기기에 받아 둔
     * 파일이 없으면 APK 에 든 파일과 비교한다. 둘 다 없는 파일은 여기서 받지
     * 않는다(처음 받는 건 위의 누락 단계와 화면에서 필요할 때 받는 경로가 맡는다).
     * 해시는 파일 크기·수정 시각과 함께 적어 두고, 둘이 같으면 다시 계산하지 않는다.
     */
    fun refreshChangedImages(baseUrl: String): Int {
        val raw = GitHubClient.fetchRemoteText(baseUrl, ASSET_HASHES_JSON) ?: return 0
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
            if (GitHubClient.downloadBinary("$baseUrl/$folder/$encodedName", localFile)) {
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
            onImagesChanged()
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

    private fun hashCacheFile(): File = File(dataDir(), HASH_CACHE_NAME)

    private fun readHashCache(): MutableMap<String, String> = runCatching {
        val f = hashCacheFile()
        if (!f.exists()) return@runCatching null
        JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonObject.entrySet()
            .associateTo(HashMap()) { (k, v) -> k to v.asString }
    }.getOrNull() ?: HashMap()

    private fun writeHashCache(cache: Map<String, String>) {
        runCatching {
            SafeFile.writeText(hashCacheFile(), gson.toJson(cache))
        }
    }
}
