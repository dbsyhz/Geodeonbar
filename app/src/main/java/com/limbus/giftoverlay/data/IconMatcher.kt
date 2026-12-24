package com.limbus.giftoverlay.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackData
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 보유 목록 칸 그림을 기프트 아이콘과 대조한다.
 *
 * 아이콘마다 8x8 특징 벡터(공간 + 색 히스토그램)를 한 번 계산해 파일에 두고 쓴다.
 * 표시용 아이콘 캐시는 건드리지 않는다.
 */
class IconMatcher(
    private val packs: () -> List<PackData>,
    /** packs.json version. 바뀌면 파일 캐시를 버린다. */
    private val version: () -> Int,
    /** 표시용 캐시를 거치지 않고 아이콘을 읽는다 */
    private val decodeIcon: (GiftData) -> Bitmap?,
    private val cacheFile: () -> File
) {
    companion object {
        private const val FEATURE_CACHE_MAGIC = 0x47444246 // "GDBF"
        private const val FEATURE_SPATIAL_LEN = 64 * 3
        private const val FEATURE_HIST_LEN = 64

        /** 겹쳐 보기: 아이콘을 줄이는 크기와 상하좌우로 흔들어 보는 폭(줄인 픽셀) */
        private const val ART_SIZE = 48
        private const val ART_JITTER = 2

        /**
         * 획득 팝업 그림이 이만큼 같아야 이름으로 고른 기프트가 맞다고 본다. 맞는 기프트는 대부분
         * 0.9 를 넘고, 틀린 기프트가 넘는 것은 그림이 원래 닮은 잔영끼리와 시계끼리뿐이다.
         */
        const val POPUP_ART_MIN = 0.85f
    }

    private class IconFeature(val spatial: FloatArray, val hist: FloatArray)

    @Volatile private var iconVectorCache: List<Pair<GiftData, IconFeature>>? = null

    /**
     * 뱅크를 버린다. 처음 쓸 때 만들어 들고 있는데, APK 에는 아이콘이 없고 팩을 만날 때마다
     * 받으므로 앱을 켠 직후 만든 뱅크는 거의 비어 있다. 새 아이콘을 받았으면 버린다.
     */
    fun invalidate() {
        iconVectorCache = null
    }

    /** 그림이 바뀌었다. 파일 캐시까지 버린다. */
    fun invalidateWithFile() {
        cacheFile().delete()
        iconVectorCache = null
    }

    /**
     * 칸이 비어 있는지. 디테일이 거의 없으면 아이콘이 없는 자리로 본다.
     * '통상' 구역의 점선 자리표시자도 여기에 걸린다.
     */
    fun isSlotBlank(slotBitmap: Bitmap): Boolean =
        extractCenterFeature(slotBitmap, isSlot = true) == null

    /**
     * 칸 하나를 기프트로 알아낸다. 후보를 지금 팩으로 좁히면 5개 안팎이라 어두운 아이콘도
     * 구분된다(헬스치킨 '오염된 실과 바늘': 전체 265개 중 9위 0.629, 팩 안에서는 1위로 2위와
     * 0.110 차이). 지금 팩에서 못 찾으면 층 후보(upTo 면 지나온 층 전체)에서 더 엄격하게 본다.
     */
    fun match(
        slotBitmap: Bitmap,
        currentPackId: String?,
        floor: Int?,
        difficulty: Difficulty,
        upTo: Boolean
    ): GiftData? {
        val all = getOrBuildIconVectors()
        if (currentPackId != null) {
            val packGiftIds = packs().firstOrNull { it.packId == currentPackId }?.gifts?.map { it.id }?.toSet()
            if (!packGiftIds.isNullOrEmpty()) {
                val narrowed = all.filter { it.first.id in packGiftIds }
                if (narrowed.isNotEmpty()) {
                    matchGiftByIcon(slotBitmap, narrowed, 0.60f, 0.08f)?.let { return it }
                }
            }
        }
        val pool = NameMatcher.giftPoolForFloor(packs(), floor, upTo = upTo, difficulty = difficulty)
        if (pool != null) {
            val ids = pool.flatMap { pack -> pack.gifts.map { it.id } }.toSet()
            val narrowed = all.filter { it.first.id in ids }
            if (narrowed.isNotEmpty()) return matchGiftByIcon(slotBitmap, narrowed, 0.72f, 0.05f)
            return null
        }
        return matchGiftByIcon(slotBitmap, all, 0.72f, 0.05f)
    }

    /**
     * 획득 팝업의 그림이 [icon] 과 같은 그림인지. 1 이면 똑같다.
     *
     * [art] 는 아이콘이 그려지는 정사각형이다. 거기에 아이콘 파일을 그대로 겹쳐, 아이콘이
     * 불투명한 곳의 색만 견준다. 테두리·등급 막대·속성 마크·배경이 끼지 않아 [match] 의 8x8
     * 특징보다 훨씬 잘 갈린다(팝업 160여 장: 맞는 기프트 중앙값 0.96, 틀린 조합 8만여 개 중
     * 0.85 를 넘은 것은 잔영끼리와 시계끼리뿐). 어느 기프트인지 고르는 데가 아니라 이름으로
     * 고른 하나가 맞는지 보는 데만 쓴다.
     */
    fun popupArtScore(frame: Bitmap, art: Rect, icon: Bitmap): Float {
        val n = ART_SIZE
        val big = n + 2 * ART_JITTER
        // 아이콘 파일은 여백이 잘려 있다. 긴 변에 맞춰 가운데 놓는다.
        val side = maxOf(icon.width, icon.height)
        val iconPx = boxDown(icon, -(side - icon.width) / 2f, -(side - icon.height) / 2f, side.toFloat(), n)
        val padX = art.width() * ART_JITTER.toFloat() / n
        val padY = art.height() * ART_JITTER.toFloat() / n
        val framePx = boxDown(frame, art.left - padX, art.top - padY, maxOf(art.width() + 2 * padX, art.height() + 2 * padY), big)

        val idx = (0 until n * n).filter { iconPx[it * 4 + 3] > 200f }.toIntArray()
        if (idx.size < n) return 0f
        val a = FloatArray(idx.size * 3) { iconPx[idx[it / 3] * 4 + it % 3] }
        if (!normalize(a)) return 0f
        val b = FloatArray(a.size)
        var best = 0f
        for (dy in 0..2 * ART_JITTER) for (dx in 0..2 * ART_JITTER) {
            for (k in idx.indices) {
                val at = ((idx[k] / n + dy) * big + idx[k] % n + dx) * 4
                for (c in 0..2) b[k * 3 + c] = framePx[at + c]
            }
            if (!normalize(b)) continue
            var dot = 0f
            for (i in a.indices) dot += a[i] * b[i]
            if (dot > best) best = dot
        }
        return best
    }

    /** 평균을 빼고 길이를 1 로 맞춘다. 한 색뿐이면 false. */
    private fun normalize(v: FloatArray): Boolean {
        var sum = 0.0
        for (x in v) sum += x
        val mean = (sum / v.size).toFloat()
        var sq = 0.0
        for (i in v.indices) { v[i] -= mean; sq += v[i] * v[i] }
        val norm = sqrt(sq).toFloat()
        if (norm < 1f) return false
        for (i in v.indices) v[i] /= norm
        return true
    }

    /**
     * [src] 의 정사각형(left, top, side)을 n x n 칸으로 나눠 칸마다 평균 낸 r,g,b,a(0~255).
     * 색은 투명도로 가중한다. 그림 밖은 투명으로 본다.
     */
    private fun boxDown(src: Bitmap, left: Float, top: Float, side: Float, n: Int): FloatArray {
        val x0 = left.toInt().coerceIn(0, src.width - 1)
        val y0 = top.toInt().coerceIn(0, src.height - 1)
        val x1 = (left + side).toInt().coerceIn(x0 + 1, src.width)
        val y1 = (top + side).toInt().coerceIn(y0 + 1, src.height)
        val w = x1 - x0
        val px = IntArray(w * (y1 - y0))
        src.getPixels(px, 0, w, x0, y0, w, y1 - y0)
        val out = FloatArray(n * n * 4)
        val cell = side / n
        for (gy in 0 until n) for (gx in 0 until n) {
            val fx0 = (left + gx * cell).roundToInt()
            val fy0 = (top + gy * cell).roundToInt()
            val fx1 = maxOf(fx0 + 1, (left + (gx + 1) * cell).roundToInt())
            val fy1 = maxOf(fy0 + 1, (top + (gy + 1) * cell).roundToInt())
            var r = 0f; var g = 0f; var b = 0f; var a = 0f
            for (y in maxOf(fy0, y0) until minOf(fy1, y1)) for (x in maxOf(fx0, x0) until minOf(fx1, x1)) {
                val p = px[(y - y0) * w + x - x0]
                val al = Color.alpha(p).toFloat()
                r += Color.red(p) * al; g += Color.green(p) * al; b += Color.blue(p) * al; a += al
            }
            val o = (gy * n + gx) * 4
            if (a > 0f) { out[o] = r / a; out[o + 1] = g / a; out[o + 2] = b / a }
            out[o + 3] = a / ((fx1 - fx0) * (fy1 - fy0))
        }
        return out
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

    private fun getOrBuildIconVectors(): List<Pair<GiftData, IconFeature>> {
        iconVectorCache?.let { return it }

        val giftsById = LinkedHashMap<String, GiftData>()
        for (pack in packs()) {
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
            val bmp = decodeIcon(gift) ?: continue
            val feat = extractCenterFeature(bmp, isSlot = false)
            bmp.recycle()
            if (feat == null) continue
            built.add(gift to feat)
        }
        iconVectorCache = built
        runCatching { writeFeatureCache(built) }
        return built
    }

    private fun readFeatureCache(): Map<String, IconFeature>? = runCatching {
        val f = cacheFile()
        if (!f.exists()) return@runCatching null
        DataInputStream(f.inputStream().buffered()).use { input ->
            if (input.readInt() != FEATURE_CACHE_MAGIC) return@runCatching null
            if (input.readInt() != version()) return@runCatching null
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
        val dir = cacheFile().parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val tmp = File.createTempFile("feat_", ".tmp", dir)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(FEATURE_CACHE_MAGIC)
                out.writeInt(version())
                out.writeInt(entries.size)
                for ((gift, feat) in entries) {
                    out.writeUTF(gift.id)
                    for (v in feat.spatial) out.writeFloat(v)
                    for (v in feat.hist) out.writeFloat(v)
                }
            }
            val target = cacheFile()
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
}
