package com.limbus.giftoverlay.data

import com.limbus.giftoverlay.util.SafeFile
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.ObservationConfig
import com.limbus.giftoverlay.model.ObservationGift
import com.limbus.giftoverlay.model.PackConfig
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.PackData
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * 외부 사용자 폴더(Android/data/com.limbus.giftoverlay/files/LimbusOverlay/)에서
 * packs.json과 icons 폴더의 PNG 이미지를 불러옵니다.
 * 게임 패치 시 앱을 재빌드하지 않고 파일만 수정·추가하면 즉시 반영됩니다.
 */
class PackRepository(private val context: Context) {

    companion object {
        private const val OBSERVATION_JSON = "observation.json"
        /** 기프트 이름 전체 목록(게임 id → 이름). 테마팩 고유가 아닌 기프트도 기록하려고 쓴다. */
        private const val GIFT_NAMES_JSON = "gift_names.json"
        /** 테마팩 고유가 아닌 기프트의 기록용 id 앞머리. 'g9002' 처럼 게임 id 를 붙인다. */
        const val COMMON_GIFT_PREFIX = "g"
        /** 표시용 기프트 아이콘 캐시 예산 (KB) */
        private const val ICON_CACHE_KB = 6 * 1024
        /** 팩 커버 캐시 예산 (KB). 위저드 그리드가 120장을 훑으므로 상한이 필요하다. */
        private const val PACK_IMAGE_CACHE_KB = 12 * 1024
        /** 아이콘 매칭용 특징 벡터 파일 캐시 */
        private const val FEATURE_CACHE_NAME = "icon_features.bin"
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

    /** 보유 목록 칸 그림 ↔ 기프트 아이콘 대조 */
    private val iconMatcher = IconMatcher(
        packs = { config.packs },
        version = { config.version },
        decodeIcon = ::decodeGiftIconUncached,
        cacheFile = { File(dataDir, FEATURE_CACHE_NAME) }
    )

    /** 그림만 바뀐 이미지를 다시 받는다 */
    private val assetHashSync = AssetHashSync(
        context = context,
        dataDir = { dataDir },
        safeDataFile = ::safeDataFile,
        onImagesChanged = { iconMatcher.invalidateWithFile() }
    )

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

    private val giftNamesFile: File
        get() = File(dataDir, GIFT_NAMES_JSON)

    private data class GiftNames(
        val version: Int = 0,
        val names: Map<String, String> = emptyMap(),
        /** 게임 번호 → 키워드(화상·출혈 …). '공통' 은 없다. 예전 파일에는 이 칸이 없다. */
        val keywords: Map<String, String>? = null,
        /** 게임 번호 → 등급("1"~"5", "EX"). 예전 파일에는 이 칸이 없다. */
        val tiers: Map<String, String>? = null
    )

    /** 이름(정규화) → 게임 번호. 테마팩 기프트는 id 가 옛 번호라 이름으로 게임 번호를 찾는다. */
    @Volatile private var gameIdByName: Pair<GiftNames, Map<String, String>>? = null

    @Volatile private var giftNames: GiftNames = GiftNames()

    /** 이름 대조 후보: 테마팩 기프트 전부 + 테마팩에 없는 기프트(g<게임 id>) */
    @Volatile private var anyGiftCache: Triple<PackConfig, GiftNames, List<GiftData>>? = null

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
        copyAssetIfNewer(GIFT_NAMES_JSON, giftNamesFile)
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
        iconMatcher.invalidate()
        val raw = runCatching { jsonFile.readText(Charsets.UTF_8) }.getOrDefault("")
        config = runCatching { gson.fromJson(raw, PackConfig::class.java) }
            .getOrNull() ?: PackConfig()
        loadObservation()
        giftNames = runCatching {
            gson.fromJson(giftNamesFile.readText(Charsets.UTF_8), GiftNames::class.java)
        }.getOrNull() ?: GiftNames()
        anyGiftCache = null
        return config
    }

    /**
     * 기록·대조용 기프트 전체. 같은 이름이 테마팩에 있으면 테마팩 id 를 쓴다(보유 표시와
     * 어긋나지 않게). 없으면 'g<게임 id>' 이고 아이콘은 관측 아이콘 자리(egogift_<id>)다.
     */
    fun allGiftsForNameMatch(): List<GiftData> {
        val cfg = config
        val names = giftNames
        // 데이터를 다시 읽으면 객체가 바뀐다. 내용 비교는 비싸므로 같은 객체인지만 본다.
        anyGiftCache?.let { (c, n, v) -> if (c === cfg && n === names) return v }
        val packGifts = cfg.packs.flatMap { it.gifts }.distinctBy { it.id }
        val byName = packGifts.associateBy { NameMatcher.normalize(it.name) }
        val common = names.names.mapNotNull { (gameId, name) ->
            if (NameMatcher.normalize(name) in byName) null
            else GiftData("$COMMON_GIFT_PREFIX$gameId", name, emptyList(), "icons/egogift_$gameId.png")
        }
        val list = packGifts + common
        anyGiftCache = Triple(cfg, names, list)
        return list
    }

    /**
     * 기프트의 키워드(화상·출혈·진동·파열·침잠·호흡·충전·참격·관통·타격). 공통이거나
     * 모르면 null. id 가 'g<게임 번호>' 나 게임 번호면 그대로, 테마팩 기프트면 이름으로 찾는다.
     */
    fun keywordOf(gift: GiftData): String? = lookupByGameId(gift, giftNames.keywords)

    /** 기프트의 등급("1"~"5", "EX"). 모르면 null. */
    fun tierOf(gift: GiftData): String? = lookupByGameId(gift, giftNames.tiers)

    private fun lookupByGameId(gift: GiftData, table: Map<String, String>?): String? {
        if (table == null) return null
        val names = giftNames
        val raw = gift.id.removePrefix(COMMON_GIFT_PREFIX)
        if (raw.isNotEmpty() && raw.all { it.isDigit() }) table[raw]?.let { return it }
        val byName = gameIdByName?.takeIf { it.first === names }?.second
            ?: names.names.entries.associate { (id, n) -> NameMatcher.normalize(n) to id }
                .also { gameIdByName = names to it }
        return byName[NameMatcher.normalize(gift.name)]?.let { table[it] }
    }

    /** 기록에 적힌 id 로 기프트를 찾는다. 테마팩 기프트, 아니면 'g<게임 id>'. */
    fun resolveGift(id: String): GiftData? {
        config.packs.firstNotNullOfOrNull { p -> p.gifts.firstOrNull { it.id == id } }?.let { return it }
        if (!id.startsWith(COMMON_GIFT_PREFIX)) return null
        val gameId = id.removePrefix(COMMON_GIFT_PREFIX)
        val name = giftNames.names[gameId] ?: observationById[gameId]?.name ?: return null
        return GiftData(id, name, emptyList(), "icons/egogift_$gameId.png")
    }

    /**
     * 테마팩 고유 기프트에서 못 찾은 이름판 글자를 기프트 전체에서 찾는다.
     * 후보가 480개라 느슨하게 맞추면 엉뚱한 것이 걸린다. 그대로 같거나, 다섯 글자 이상에서
     * 한 글자만 다르고 그런 후보가 하나뿐일 때만 받는다. 두 번째 값은 그대로 같은지.
     */
    fun matchAnyGiftByName(ocrText: String): Pair<GiftData, Boolean>? =
        NameMatcher.matchStrict(allGiftsForNameMatch(), ocrText)

    fun getAllPacks(): List<PackData> = config.packs

    /**
     * GitHub 저장소(dbsyhz/Geodeonbar)에서 최신 packs.json 버전을 확인하고,
     * 새 버전이 있거나 누락된 아이콘이 있으면 백그라운드에서 자동 반영합니다.
     */
    fun syncFromGitHub(): SyncResult {
        val (baseUrl, remoteRaw) = GitHubClient.fetchRemotePacksJson()
            ?: return SyncResult(false, config.version, config.packs.size, 0)
        val remoteConfig = runCatching { gson.fromJson(remoteRaw, PackConfig::class.java) }.getOrNull()
            ?: return SyncResult(false, config.version, config.packs.size, 0)
        if (remoteConfig.packs.isEmpty()) {
            return SyncResult(false, config.version, config.packs.size, 0)
        }

        val isNewer = remoteConfig.version > config.version
        if (isNewer) {
            if (!dataDir.exists()) dataDir.mkdirs()
            SafeFile.writeText(jsonFile, remoteRaw)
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
                if (GitHubClient.downloadBinary(iconUrl, localFile)) {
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
            if (GitHubClient.downloadBinary(packUrl, localFile)) {
                downloadedIcons++
                consecutivePackMiss = 0
            } else {
                consecutivePackMiss++
            }
        }

        // 이름은 그대로인데 그림만 바뀐 파일. 위 두 단계는 파일이 있으면 건너뛰므로
        // 해시 목록과 비교해 다른 것만 다시 받는다.
        downloadedIcons += assetHashSync.refreshChangedImages(baseUrl)

        // 관측 기프트 목록. 아이콘은 고르는 화면에서 보일 때 받는다.
        val observationUpdated = GitHubClient.fetchRemoteText(baseUrl, OBSERVATION_JSON)?.let { raw ->
            val remote = runCatching { gson.fromJson(raw, ObservationConfig::class.java) }.getOrNull()
            if (remote != null && remote.gifts.isNotEmpty() && remote.version > observation.version) {
                if (!dataDir.exists()) dataDir.mkdirs()
                SafeFile.writeText(observationFile, raw)
                true
            } else false
        } ?: false

        // 기프트 이름 전체 목록. 새 기프트가 나오면 늘어난다.
        val namesUpdated = GitHubClient.fetchRemoteText(baseUrl, GIFT_NAMES_JSON)?.let { raw ->
            val remote = runCatching { gson.fromJson(raw, GiftNames::class.java) }.getOrNull()
            if (remote != null && remote.names.isNotEmpty() && remote.version > giftNames.version) {
                SafeFile.writeText(giftNamesFile, raw)
                true
            } else false
        } ?: false

        if (isNewer || downloadedIcons > 0 || observationUpdated || namesUpdated) {
            reload()
            return SyncResult(true, config.version, config.packs.size, downloadedIcons)
        }
        return SyncResult(false, config.version, config.packs.size, 0)
    }

    /**
     * 기기에 없는 통상 기프트 아이콘을 받는다(전부 해서 5MB 안팎, 받은 것은 다시 안 받는다).
     * 획득 팝업 그림을 아이콘과 겹쳐 확인하는데, 아이콘이 없으면 그 확인을 못 해서
     * 이름이 짧은 통상 기프트를 놓친다. 오래 걸릴 수 있어 [syncFromGitHub] 와 따로 부른다.
     */
    fun downloadCommonGiftIcons(): Int {
        val bundled = runCatching {
            context.assets.list("LimbusOverlay/icons")?.toSet().orEmpty()
        }.getOrDefault(emptySet())
        val base = GitHubClient.RAW_BASES.first()
        var downloaded = 0
        var consecutiveMiss = 0
        for (gift in allGiftsForNameMatch()) {
            if (!gift.id.startsWith(COMMON_GIFT_PREFIX)) continue
            val rel = gift.icon.orEmpty()
            val localFile = safeDataFile(rel) ?: continue
            if (localFile.exists() || localFile.name in bundled) continue
            if (GitHubClient.downloadBinary("$base/icons/${localFile.name}", localFile)) {
                downloaded++
                consecutiveMiss = 0
            } else if (++consecutiveMiss >= 5) {
                break   // 인터넷이 끊겼다. 다음에 앱을 켤 때 이어서 받는다.
            }
        }
        // 전에 못 받아 포기해 둔 것도 이제 있을 수 있다.
        if (downloaded > 0) failedGiftRemote.clear()
        return downloaded
    }

    /** GitHub Releases 최신 태그가 지금 버전보다 높으면 업데이트 정보를 돌려준다. */
    fun checkLatestRelease(currentVersionName: String): ReleaseInfo? =
        GitHubClient.checkLatestRelease(currentVersionName)

    fun downloadApk(urlStr: String, outFile: File, onProgress: (Int) -> Unit): Boolean =
        GitHubClient.downloadApk(urlStr, outFile, onProgress)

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

    /**
     * 히든 팩에서만 나오는 기프트인지. 히든 팩은 루트에 짜 둘 수 없어서, 이름을 못 읽으면 그 층에
     * 짜 둔 다른 팩으로 남는다. 그때 '이 팩에서 못 나오는 기프트' 라고 버리면 안 된다.
     */
    fun isHiddenPackGift(giftId: String): Boolean {
        val owners = getPackIdsOfGift(giftId)
        return owners.isNotEmpty() && owners.all { getPackById(it)?.hidden == true }
    }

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
        for (base in GitHubClient.RAW_BASES) {
            if (GitHubClient.downloadBinary("$base/icons/$encodedName", localFile)) {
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
            if (GitHubClient.RAW_BASES.any { base -> GitHubClient.downloadBinary("$base/pack_icons/$encodedName", localFile) }) {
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


    // ---------------------------------------------------------------- 층·난이도 (PackRules)

    /** 그 난이도에서 이 팩이 나올 수 있는 층. 난이도를 모르면 합집합. */
    fun floorsOf(pack: PackData, difficulty: Difficulty): List<Int> = PackRules.floorsOf(pack, difficulty)

    fun canAppearOn(pack: PackData, floor: Int, difficulty: Difficulty): Boolean =
        PackRules.canAppearOn(pack, floor, difficulty)

    /** 이 층에서 이 팩을 만났다는 것이 가리키는 난이도. 한쪽에서만 나오면 그쪽, 아니면 UNKNOWN. */
    fun difficultyHint(pack: PackData, floor: Int): Difficulty = PackRules.difficultyHint(pack, floor)

    // ---------------------------------------------------------------- 이름 대조 (NameMatcher)

    fun matchPackFromOcr(
        ocrText: String,
        floor: Int? = null,
        @Suppress("UNUSED_PARAMETER") difficulty: Difficulty = Difficulty.UNKNOWN
    ): PackData? = NameMatcher.matchPack(config.packs, ocrText, floor)

    fun matchPackByPrefix(ocrText: String, floor: Int?): PackData? =
        NameMatcher.matchPackByPrefix(config.packs, ocrText, floor)

    fun matchGiftFromOcr(
        ocrText: String,
        preferPackId: String? = null,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? = NameMatcher.matchGift(config.packs, ocrText, preferPackId, floor, difficulty)

    /** 보유 목록 전용. 지나온 층 전체에서 나올 수 있는 것만 본다. */
    fun matchGiftFromOwnedList(
        ocrText: String,
        preferPackId: String?,
        floor: Int?,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? = NameMatcher.matchGiftFromOwnedList(config.packs, ocrText, preferPackId, floor, difficulty)

    // ---------------------------------------------------------------- 아이콘 대조 (IconMatcher)

    fun isSlotBlank(slotBitmap: Bitmap): Boolean = iconMatcher.isSlotBlank(slotBitmap)

    fun matchGiftByIcon(
        slotBitmap: Bitmap,
        currentPackId: String? = null,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? = iconMatcher.match(slotBitmap, currentPackId, floor, difficulty, upTo = false)

    /** 획득 팝업의 그림이 이 기프트의 아이콘과 같은 정도(0~1). 기기에 아이콘이 없으면 null. */
    fun popupArtScore(frame: Bitmap, art: android.graphics.Rect, giftId: String): Float? {
        val icon = resolveGift(giftId)?.let { loadGiftIcon(it) } ?: return null
        return iconMatcher.popupArtScore(frame, art, icon)
    }

    /** 보유 목록 전용 아이콘 대조. 지나온 층 전체를 본다. */
    fun matchOwnedIconByFloor(
        slotBitmap: Bitmap,
        currentPackId: String?,
        floor: Int?,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? = iconMatcher.match(slotBitmap, currentPackId, floor, difficulty, upTo = true)

    /** 새 아이콘을 받았으면 대조용 뱅크를 다시 만들게 한다. */
    fun invalidateIconVectors() = iconMatcher.invalidate()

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
}
