package com.limbus.giftoverlay.ocr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class ScreenAnalyzer(private val repository: PackRepository) {

    data class DetectionResult(
        val detectedFloor: Int? = null,
        val detectedPackId: String? = null,
        val isDungeonMapVisible: Boolean = false,
        val isShopOrRestVisible: Boolean = false,
        val newlyAcquiredGiftIds: Set<String> = emptySet(),
        val debugSummary: String = ""
    )

    private val recognizer = TextRecognition.getClient(
        KoreanTextRecognizerOptions.Builder().build()
    )

    private val floorRegex = Regex("""(\d{1,2})\s*층""")

    suspend fun analyzeFrame(
        frame: Bitmap,
        safeLeft: Int,
        safeRight: Int
    ): DetectionResult {
        val rois = ScreenLayoutCalculator.computeOcrRois(
            width = frame.width,
            height = frame.height,
            safeLeft = safeLeft,
            safeRight = safeRight
        )

        // 1) 기프트 획득 팝업 우선 체크 ('E.G.O 기프트를 획득했습니다.')
        val acqHeaderText = recognizeRect(frame, rois.acquireHeader)
        if (acqHeaderText.contains("획득") && acqHeaderText.contains("기프트")) {
            val giftNameText = recognizeRect(frame, rois.acquireName)
            val matchedGift = repository.matchGiftFromOcr(giftNameText)
            if (matchedGift != null) {
                return DetectionResult(
                    newlyAcquiredGiftIds = setOf(matchedGift.id),
                    debugSummary = "획득 감지: ${matchedGift.name}"
                )
            }
        }

        // 2) 시작 기프트 관측 화면 체크 ('선택한 E.G.O 기프트' 3슬롯)
        val obsHeaderText = recognizeRect(frame, rois.obsHeader)
        if (obsHeaderText.contains("선택한") && obsHeaderText.contains("기프트")) {
            val foundIds = mutableSetOf<String>()
            for (slotRect in rois.obsSlots) {
                val slotText = recognizeRect(frame, slotRect)
                val firstLine = slotText.lines().firstOrNull().orEmpty()
                val matched = repository.matchGiftFromOcr(firstLine)
                    ?: repository.matchGiftFromOcr(slotText)
                if (matched != null) {
                    foundIds.add(matched.id)
                }
            }
            if (foundIds.isNotEmpty()) {
                return DetectionResult(
                    newlyAcquiredGiftIds = foundIds,
                    debugSummary = "시작 관측 기프트 ${foundIds.size}개 등록"
                )
            }
        }

        // 3) 보유 E.G.O 기프트 목록 모달 우선 체크 (뒤쪽 맵 텍스트가 남아 있어도 모달을 먼저 처리)
        if (isOwnedTabActive(frame, rois.ownedTabBox)) {
            val listHeaderText = recognizeRect(frame, rois.giftListHeader)
            if (listHeaderText.contains("기프트") || listHeaderText.contains("보유")) {
                val foundIds = mutableSetOf<String>()
                var row0Matched = 0

                for ((idx, slotRect) in rois.themeGiftSlots.withIndex()) {
                    if (idx >= 5 && row0Matched < 4) break
                    val slotBmp = runCatching {
                        Bitmap.createBitmap(frame, slotRect.left, slotRect.top, slotRect.width(), slotRect.height())
                    }.getOrNull() ?: continue
                    val iconMatched = try {
                        repository.matchGiftByIcon(slotBmp)
                    } finally {
                        slotBmp.recycle()
                    }
                    if (iconMatched != null) {
                        foundIds.add(iconMatched.id)
                        if (idx < 5) row0Matched++
                    }
                }

                val bodyText = recognizeRect(frame, rois.giftListBody, boostContrast = true)
                val matchedGift = repository.matchGiftFromOcr(bodyText)
                if (matchedGift != null) {
                    foundIds.add(matchedGift.id)
                }

                if (foundIds.isNotEmpty()) {
                    return DetectionResult(
                        newlyAcquiredGiftIds = foundIds,
                        isShopOrRestVisible = true,
                        debugSummary = "보유 기프트 ${foundIds.size}개 자동 동기화"
                    )
                }
            }
        }

        // 4) 던전 맵/상점 좌측 상단 체크 ('N층 탐사 중' + '테마팩 이름')
        val mapText = recognizeRect(frame, rois.mapFloorPack, boostContrast = true)
        if (mapText.contains("탐사") || floorRegex.containsMatchIn(mapText)) {
            val floor = floorRegex.find(mapText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
            val pack = repository.matchPackFromOcr(mapText)
            return DetectionResult(
                detectedFloor = floor,
                detectedPackId = pack?.packId,
                isDungeonMapVisible = true,
                debugSummary = "${floor ?: "?"}층 · ${pack?.packName ?: "고유에깊 없음"}"
            )
        }
        if (mapText.contains("상점") || mapText.contains("쉼터") || mapText.contains("합성")) {
            return DetectionResult(
                isShopOrRestVisible = true,
                debugSummary = "상점/쉼터 화면"
            )
        }

        return DetectionResult()
    }

    private suspend fun recognizeRect(source: Bitmap, rect: Rect, boostContrast: Boolean = false): String {
        val cropped = runCatching {
            Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
        }.getOrNull() ?: return ""

        val target = if (boostContrast) enhanceForOcr(cropped) else cropped
        return try {
            val image = InputImage.fromBitmap(target, 0)
            suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result.text.orEmpty())
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume("")
                    }
            }
        } finally {
            if (target !== cropped) target.recycle()
            cropped.recycle()
        }
    }

    private fun enhanceForOcr(src: Bitmap): Bitmap {
        val scale = if (src.height < 220) 2 else 1
        val outW = (src.width * scale).coerceAtLeast(1)
        val outH = (src.height * scale).coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val contrast = 1.75f
        val brightness = 24f
        val cm = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, brightness,
                0f, contrast, 0f, 0f, brightness,
                0f, 0f, contrast, 0f, brightness,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(src, null, Rect(0, 0, outW, outH), paint)
        return out
    }

    private fun isOwnedTabActive(frame: Bitmap, rect: Rect): Boolean {
        val w = rect.width()
        val h = rect.height()
        if (w <= 0 || h <= 0) return false
        var orangeCount = 0
        val stepX = (w / 24).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                val px = frame.getPixel(x, y)
                if (Color.red(px) > 180 && Color.green(px) > 90 && Color.blue(px) < 60) {
                    orangeCount++
                    if (orangeCount >= 12) return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    fun close() {
        recognizer.close()
    }
}
