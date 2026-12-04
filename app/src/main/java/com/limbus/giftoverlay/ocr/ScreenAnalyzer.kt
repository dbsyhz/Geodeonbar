package com.limbus.giftoverlay.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class ScreenAnalyzer(private val repository: PackRepository) {

    data class DetectionResult(
        val detectedFloor: Int? = null,
        val detectedPackId: String? = null,
        val isDungeonMapVisible: Boolean = false,
        val isShopOrRestVisible: Boolean = false,
        val isPackSelectVisible: Boolean = false,
        val isNodeEnterVisible: Boolean = false,
        val isRunClearVisible: Boolean = false,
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
        safeRight: Int,
        skipObsCheck: Boolean = false
    ): DetectionResult = coroutineScope {
        val rois = ScreenLayoutCalculator.computeOcrRois(
            width = frame.width,
            height = frame.height,
            safeLeft = safeLeft,
            safeRight = safeRight
        )

        // 0) 보유 E.G.O 기프트 목록 모달 우선 체크 (초고속 픽셀 검사로 주황 테두리가 있을 때만 OCR 실행)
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
                    return@coroutineScope DetectionResult(
                        newlyAcquiredGiftIds = foundIds,
                        isShopOrRestVisible = true,
                        debugSummary = "보유 기프트 ${foundIds.size}개 자동 동기화"
                    )
                }
            }
        }

        // 핵심 3~4개 영역을 코루틴으로 병렬 OCR 실행 (1층 입장 후에는 시작 관측 OCR 자동 생략)
        val acqDeferred = async { recognizeRect(frame, rois.acquireHeader) }
        val packHeaderDeferred = async { recognizeRect(frame, rois.packSelectHeader, boostContrast = true) }
        val mapDeferred = async { recognizeRect(frame, rois.mapFloorPack, boostContrast = true) }
        val shopDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.shopHeader) } else null
        val enterDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.enterButton, boostContrast = true) } else null
        val victoryDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.victoryHeader, boostContrast = true) } else null
        val obsDeferred = if (!skipObsCheck) async { recognizeRect(frame, rois.obsHeader) } else null

        // 1) 기프트 획득 팝업 우선 체크 ('E.G.O 기프트를 획득했습니다.')
        val acqHeaderText = acqDeferred.await()
        if (acqHeaderText.contains("획득") && acqHeaderText.contains("기프트")) {
            val giftNameText = recognizeRect(frame, rois.acquireName)
            val matchedGift = repository.matchGiftFromOcr(giftNameText)
            if (matchedGift != null) {
                return@coroutineScope DetectionResult(
                    newlyAcquiredGiftIds = setOf(matchedGift.id),
                    debugSummary = "획득 감지: ${matchedGift.name}"
                )
            }
        }

        // 2) 시작 기프트 관측 화면 체크 (1층 진입 전에만 수행)
        if (obsDeferred != null) {
            val obsHeaderText = obsDeferred.await()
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
                    return@coroutineScope DetectionResult(
                        newlyAcquiredGiftIds = foundIds,
                        debugSummary = "시작 관측 기프트 ${foundIds.size}개 등록"
                    )
                }
            }
        }

        // 3) 테마팩 선택 화면 체크 ('N층 테마팩 선택') -> 반드시 층수(1~15층)가 함께 인식될 때만 활성화
        val packHeaderText = packHeaderDeferred.await()
        val packSelectFloor = floorRegex.find(packHeaderText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
        if (packSelectFloor != null && (packHeaderText.contains("테마팩") || packHeaderText.contains("선택"))) {
            return@coroutineScope DetectionResult(
                detectedFloor = packSelectFloor,
                isPackSelectVisible = true,
                debugSummary = "${packSelectFloor}층 테마팩 선택 화면"
            )
        }

        // 4) 클리어 화면('전투 승리' / '우수 사원') 체크 -> 새 판 자동 초기화 트리거
        val mapText = mapDeferred.await()
        val victoryText = victoryDeferred?.await().orEmpty()
        val clearCheckText = "$mapText $victoryText"
        val isRunClear = clearCheckText.contains("전투 승리") ||
            clearCheckText.contains("전투승리") ||
            clearCheckText.contains("우수 사원") ||
            clearCheckText.contains("우수사원") ||
            clearCheckText.contains("대미지 기여량")
        if (isRunClear) {
            return@coroutineScope DetectionResult(
                isRunClearVisible = true,
                debugSummary = "클리어 화면 감지 (새 판 자동 초기화)"
            )
        }

        // 5) 던전 맵/노드 입장 직전('입장' 버튼) 체크
        val enterText = enterDeferred?.await().orEmpty()
        val isNodeEnter = enterText.contains("입장")
        val parsedFloor = floorRegex.find(mapText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
        val parsedPack = repository.matchPackFromOcr(mapText)
        if (mapText.contains("탐사") || (parsedFloor != null && parsedPack != null) || isNodeEnter) {
            return@coroutineScope DetectionResult(
                detectedFloor = parsedFloor,
                detectedPackId = parsedPack?.packId,
                isDungeonMapVisible = true,
                isNodeEnterVisible = isNodeEnter,
                debugSummary = "${parsedFloor ?: "?"}층 · ${parsedPack?.packName ?: "고유에깊 없음"}"
            )
        }
        val shopText = (shopDeferred?.await().orEmpty() + " " + packHeaderText + " " + mapText)
        val shopKeywords = listOf("상점", "쉼터", "합성", "강화", "판매", "휴식", "회복", "새로고침", "인격 교체")
        if (shopKeywords.any { shopText.contains(it) }) {
            return@coroutineScope DetectionResult(
                isShopOrRestVisible = true,
                debugSummary = "상점/쉼터 화면"
            )
        }

        DetectionResult()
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
