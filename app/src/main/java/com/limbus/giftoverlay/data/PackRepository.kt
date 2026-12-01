package com.limbus.giftoverlay.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.google.gson.Gson
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackConfig
import com.limbus.giftoverlay.model.PackData
import java.io.File
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 외부 사용자 폴더(Android/data/com.limbus.giftoverlay/files/LimbusOverlay/)에서
 * packs.json과 icons 폴더의 PNG 이미지를 불러옵니다.
 * 게임 패치 시 앱을 재빌드하지 않고 파일만 수정·추가하면 즉시 반영됩니다.
 */
class PackRepository(private val context: Context) {

    private val gson = Gson()
    private var config: PackConfig = PackConfig()
    private val iconCache = mutableMapOf<String, Bitmap?>()
    private var iconVectorCache: List<Pair<GiftData, FloatArray>>? = null

    val dataDir: File
        get() = File(context.getExternalFilesDir(null), "LimbusOverlay")

    val iconsDir: File
        get() = File(dataDir, "icons")

    val jsonFile: File
        get() = File(dataDir, "packs.json")

    fun ensureDefaultFilesAndLoad(): PackConfig {
        if (!dataDir.exists()) dataDir.mkdirs()
        if (!iconsDir.exists()) iconsDir.mkdirs()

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
        return reload()
    }

    fun reload(): PackConfig {
        iconCache.clear()
        iconVectorCache = null
        val raw = runCatching { jsonFile.readText(Charsets.UTF_8) }.getOrDefault("")
        config = runCatching { gson.fromJson(raw, PackConfig::class.java) }
            .getOrNull() ?: PackConfig()
        return config
    }

    fun getAllPacks(): List<PackData> = config.packs

    fun countDownloadedIcons(): Int {
        val extNames = iconsDir.listFiles { f -> f.isFile && f.name.endsWith(".png", ignoreCase = true) }
            ?.map { it.name }
            .orEmpty()
        val assetNames = runCatching {
            context.assets.list("LimbusOverlay/icons")
                ?.filter { it.endsWith(".png", ignoreCase = true) }
                .orEmpty()
        }.getOrDefault(emptyList())
        return (extNames + assetNames).toSet().size
    }

    fun getPackById(packId: String?): PackData? =
        config.packs.firstOrNull { it.packId == packId }

    fun loadGiftIcon(gift: GiftData): Bitmap? {
        if (gift.icon.isBlank()) return null
        if (iconCache.containsKey(gift.icon)) return iconCache[gift.icon]

        val file = File(dataDir, gift.icon)
        val bmp = if (file.exists()) {
            BitmapFactory.decodeFile(file.absolutePath)
        } else {
            runCatching {
                context.assets.open("LimbusOverlay/${gift.icon}").use {
                    BitmapFactory.decodeStream(it)
                }
            }.getOrNull()
        }
        iconCache[gift.icon] = bmp
        return bmp
    }

    /**
     * OCR 결과 문자열에서 가장 유사한 테마팩을 찾습니다. (띄어쓰기·특수문자·미세 오타 허용)
     */
    fun matchPackFromOcr(ocrText: String): PackData? {
        val cleaned = ocrText.replace(Regex("""\d{1,2}\s*층\s*탐사\s*중?"""), "")
        val lines = (ocrText.lines() + cleaned.lines())
            .map { normalize(it) }
            .filter { it.length >= 2 }
            .distinct()
        if (lines.isEmpty()) return null

        var bestPack: PackData? = null
        var bestScore = Int.MAX_VALUE

        for (pack in config.packs) {
            val candidates = (listOf(pack.packName) + pack.aliases).map { normalize(it) }
            for (cand in candidates) {
                if (cand.isEmpty()) continue
                for (line in lines) {
                    if (line.contains(cand) || cand.contains(line) && line.length >= cand.length - 1) {
                        return pack
                    }
                    val dist = levenshtein(line, cand)
                    val maxAllowed = if (cand.length <= 4) 1 else 2
                    if (dist <= maxAllowed && dist < bestScore) {
                        bestScore = dist
                        bestPack = pack
                    }
                }
            }
        }
        return bestPack
    }

    /**
     * OCR 결과 문자열에서 가장 유사한 에고기프트를 찾습니다.
     */
    fun matchGiftFromOcr(ocrText: String): GiftData? {
        val normFull = normalize(ocrText)
        val lines = ocrText.lines().map { normalize(it) }.filter { it.length >= 2 }
        if (normFull.length < 2) return null

        var bestGift: GiftData? = null
        var bestScore = Int.MAX_VALUE

        for (pack in config.packs) {
            for (gift in pack.gifts) {
                val candidates = (listOf(gift.name) + gift.aliases).map { normalize(it) }
                for (cand in candidates) {
                    if (cand.isEmpty()) continue
                    if (normFull.contains(cand)) return gift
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
     * 보유 E.G.O 기프트 목록 화면처럼 여러 기프트 이름이 한 번에 들어오는 OCR 텍스트에서
     * 일치하는 모든 기프트 ID를 찾아 반환합니다.
     */
    fun matchAllGiftsFromOcr(ocrText: String): Set<String> {
        val normFull = normalize(ocrText)
        if (normFull.length < 2) return emptySet()
        val matched = mutableSetOf<String>()
        for (pack in config.packs) {
            for (gift in pack.gifts) {
                val candidates = (listOf(gift.name) + gift.aliases).map { normalize(it) }
                if (candidates.any { cand -> cand.length >= 2 && normFull.contains(cand) }) {
                    matched.add(gift.id)
                }
            }
        }
        return matched
    }

    /**
     * 보유 E.G.O 기프트 화면의 '테마 팩 한정' 슬롯 이미지를 내장 아이콘들과 비교해 가장 일치하는 기프트를 찾습니다.
     */
    fun matchGiftByIcon(slotBitmap: Bitmap): GiftData? {
        val slotVec = extractCenterFeatureVector(slotBitmap, isSlot = true) ?: return null
        val vectors = getOrBuildIconVectors()
        if (vectors.isEmpty()) return null

        var bestGift: GiftData? = null
        var bestScore = 0.72f
        for ((gift, vec) in vectors) {
            var dot = 0f
            for (i in slotVec.indices) {
                dot += slotVec[i] * vec[i]
            }
            if (dot > bestScore) {
                bestScore = dot
                bestGift = gift
            }
        }
        return bestGift
    }

    private fun getOrBuildIconVectors(): List<Pair<GiftData, FloatArray>> {
        iconVectorCache?.let { return it }
        val built = mutableListOf<Pair<GiftData, FloatArray>>()
        val seenIds = mutableSetOf<String>()
        for (pack in config.packs) {
            for (gift in pack.gifts) {
                if (!seenIds.add(gift.id)) continue
                val bmp = loadGiftIcon(gift) ?: continue
                val vec = extractCenterFeatureVector(bmp, isSlot = false) ?: continue
                built.add(gift to vec)
            }
        }
        iconVectorCache = built
        return built
    }

    private fun extractCenterFeatureVector(src: Bitmap, isSlot: Boolean): FloatArray? {
        val w = src.width
        val h = src.height
        if (w < 8 || h < 8) return null

        // 슬롯은 좌상단 로마숫자(I~IV)와 외곽 육각 테두리를 피하기 위해 중앙 영역만 추출
        val left = (w * if (isSlot) 0.24f else 0.16f).toInt()
        val top = (h * if (isSlot) 0.24f else 0.16f).toInt()
        val cw = (w * if (isSlot) 0.60f else 0.68f).toInt().coerceAtLeast(4)
        val ch = (h * if (isSlot) 0.60f else 0.68f).toInt().coerceAtLeast(4)
        if (left + cw > w || top + ch > h) return null

        val cropped = Bitmap.createBitmap(src, left, top, cw, ch)
        val scaled = Bitmap.createScaledBitmap(cropped, 16, 16, true)
        if (cropped !== src) cropped.recycle()

        val pixels = IntArray(256)
        scaled.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        scaled.recycle()

        val vec = FloatArray(256 * 3)
        var sum = 0f
        for (i in 0 until 256) {
            val px = pixels[i]
            val r = Color.red(px).toFloat()
            val g = Color.green(px).toFloat()
            val b = Color.blue(px).toFloat()
            vec[i * 3] = r
            vec[i * 3 + 1] = g
            vec[i * 3 + 2] = b
            sum += r + g + b
        }
        val mean = sum / vec.size
        var sqSum = 0f
        for (i in vec.indices) {
            val d = vec[i] - mean
            vec[i] = d
            sqSum += d * d
        }
        val std = sqrt(sqSum / vec.size)
        // 빈 슬롯(단색 어두운 배경)은 바로 제외
        if (isSlot && std < 14f) return null

        val norm = sqrt(sqSum)
        if (norm < 1e-3f) return null
        for (i in vec.indices) {
            vec[i] /= norm
        }
        return vec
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
