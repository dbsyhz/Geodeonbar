package com.limbus.giftoverlay.ocr

import android.graphics.Bitmap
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

        // 3) 던전 맵 좌측 상단 체크 ('N층 탐사 중' + '테마팩 이름')
        val mapText = recognizeRect(frame, rois.mapFloorPack)
        if (mapText.contains("탐사") || floorRegex.containsMatchIn(mapText)) {
            val floor = floorRegex.find(mapText)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val pack = repository.matchPackFromOcr(mapText)
            if (pack != null) {
                return DetectionResult(
                    detectedFloor = floor,
                    detectedPackId = pack.packId,
                    debugSummary = "${floor ?: "?"}층 · ${pack.packName}"
                )
            }
        }

        return DetectionResult()
    }

    private suspend fun recognizeRect(source: Bitmap, rect: Rect): String {
        val cropped = runCatching {
            Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
        }.getOrNull() ?: return ""

        return try {
            val image = InputImage.fromBitmap(cropped, 0)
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
            cropped.recycle()
        }
    }

    fun close() {
        recognizer.close()
    }
}
