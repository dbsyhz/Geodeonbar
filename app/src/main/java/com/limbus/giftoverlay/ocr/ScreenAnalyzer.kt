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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class ScreenAnalyzer(private val repository: PackRepository) {

    data class DetectedPackSlot(
        val packId: String,
        val centerXRatio: Float
    )

    data class DetectionResult(
        val detectedFloor: Int? = null,
        val detectedPackId: String? = null,
        val isDungeonMapVisible: Boolean = false,
        val isShopOrRestVisible: Boolean = false,
        val isPackSelectVisible: Boolean = false,
        val isNodeEnterVisible: Boolean = false,
        val isRunClearVisible: Boolean = false,
        val visiblePackSlots: List<DetectedPackSlot> = emptyList(),
        val newlyAcquiredGiftIds: Set<String> = emptySet(),
        /** 시작 관측·보유 목록처럼 '지금 먹은 것'이 아닌 일괄 등록이면 true (획득 애니메이션 제외용) */
        val isBulkRegistration: Boolean = false,
        val debugSummary: String = ""
    )

    private val recognizer = TextRecognition.getClient(
        KoreanTextRecognizerOptions.Builder().build()
    )

    private val floorRegex = Regex("""(\d{1,2})\s*층""")

    // 재사용 Paint: 그레이스케일 + 대비 강조를 단일 ColorMatrix 패스로 합성 (매 프레임 객체 할당 제거)
    private val grayscalePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val cm = ColorMatrix().apply { setSaturation(0f) }
        colorFilter = ColorMatrixColorFilter(cm)
    }

    private val enhanceGrayscalePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val gray = ColorMatrix().apply { setSaturation(0f) }
        // 128(중간 밝기) 기준 대비 강조: 어두운 배경은 더 선명하게, 시안/노랑/초록 배너는 흰색으로 날아가지 않도록 유지
        val contrast = 1.35f
        val offset = 128f * (1f - contrast)
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, offset,
                0f, contrast, 0f, 0f, offset,
                0f, 0f, contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
        gray.postConcat(contrastMatrix)
        colorFilter = ColorMatrixColorFilter(gray)
    }

    // 붉은색('전투 패배')과 금색('전투 승리') 글자가 어두운 배경 위에서 선명하게 드러나도록 R 채널 가중 모노크롬 필터
    private val redGoldBoostPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val cm = ColorMatrix(
            floatArrayOf(
                1.85f, 0.25f, 0f, 0f, -30f,
                1.85f, 0.25f, 0f, 0f, -30f,
                1.85f, 0.25f, 0f, 0f, -30f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        colorFilter = ColorMatrixColorFilter(cm)
    }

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

                val bodyText = recognizeRect(frame, rois.giftListBody, boostContrast = false)
                val matchedGift = repository.matchGiftFromOcr(bodyText)
                if (matchedGift != null) {
                    foundIds.add(matchedGift.id)
                }

                if (foundIds.isNotEmpty()) {
                    return@coroutineScope DetectionResult(
                        newlyAcquiredGiftIds = foundIds,
                        isBulkRegistration = true,
                        isShopOrRestVisible = true,
                        debugSummary = "보유 기프트 ${foundIds.size}개 자동 동기화"
                    )
                }
            }
        }

        // 핵심 영역을 코루틴으로 병렬 OCR 실행 (1층 입장 후에는 시작 관측 OCR 자동 생략)
        val acqDeferred = async { recognizeRect(frame, rois.acquireHeader, boostContrast = true) }
        val packHeaderDeferred = async { recognizeRect(frame, rois.packSelectHeader, boostContrast = true) }
        val mapDeferred = async { recognizeRect(frame, rois.mapFloorPack, boostContrast = true) }
        val shopDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.shopHeader) } else null
        val enterDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.enterButton, boostContrast = true) } else null
        val victoryDeferred = if (skipObsCheck) async { recognizeRect(frame, rois.victoryHeader, customPaint = redGoldBoostPaint) } else null
        val obsDeferred = if (!skipObsCheck) async { recognizeRect(frame, rois.obsHeader) } else null

        // 1) 기프트 획득 팝업 우선 체크 ('E.G.O 기프트를 획득했습니다.')
        val acqHeaderText = acqDeferred.await()
        val isAcquirePopup = acqHeaderText.contains("획득") &&
            (acqHeaderText.contains("기프트") || acqHeaderText.contains("E.G.O", ignoreCase = true) || acqHeaderText.contains("EGO", ignoreCase = true))
        if (isAcquirePopup) {
            val giftNameText = recognizeRect(frame, rois.acquireName, boostContrast = true)
            val foundIds = repository.matchAllGiftsFromOcr(giftNameText).toMutableSet()
            if (foundIds.isEmpty()) {
                repository.matchGiftFromOcr(giftNameText)?.let { foundIds.add(it.id) }
            }
            if (foundIds.isNotEmpty()) {
                cancelAll(packHeaderDeferred, mapDeferred, shopDeferred, enterDeferred, victoryDeferred, obsDeferred)
                return@coroutineScope DetectionResult(
                    newlyAcquiredGiftIds = foundIds,
                    debugSummary = "획득 감지: ${foundIds.size}개"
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
                    cancelAll(packHeaderDeferred, mapDeferred, shopDeferred, enterDeferred, victoryDeferred)
                    return@coroutineScope DetectionResult(
                        newlyAcquiredGiftIds = foundIds,
                        isBulkRegistration = true,
                        debugSummary = "시작 관측 기프트 ${foundIds.size}개 등록"
                    )
                }
            }
        }

        // 3) 테마팩 선택 화면 체크 ('N층 테마팩 선택') -> 화면에 뜬 각 팩 이름과 X 좌표까지 함께 인식
        val packHeaderText = packHeaderDeferred.await()
        val packSelectFloor = floorRegex.find(packHeaderText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
        if (packSelectFloor != null && (packHeaderText.contains("테마팩") || packHeaderText.contains("선택"))) {
            cancelAll(mapDeferred, shopDeferred, enterDeferred, victoryDeferred)
            val stripRect = Rect(
                0,
                (frame.height * 0.58f).toInt().coerceIn(0, frame.height - 2),
                frame.width,
                (frame.height * 0.77f).toInt().coerceIn(1, frame.height)
            )
            val blocks = recognizeTextBlocks(frame, stripRect, boostContrast = true)
            val detectedSlots = mutableListOf<DetectedPackSlot>()
            val seenIds = mutableSetOf<String>()
            for ((text, boxInFrame) in blocks) {
                val matched = repository.matchPackFromOcr(text) ?: continue
                if (seenIds.add(matched.packId)) {
                    val cxRatio = (boxInFrame.exactCenterX() / frame.width.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 0.95f)
                    detectedSlots.add(DetectedPackSlot(matched.packId, cxRatio))
                }
            }
            return@coroutineScope DetectionResult(
                detectedFloor = packSelectFloor,
                isPackSelectVisible = true,
                visiblePackSlots = detectedSlots,
                debugSummary = "${packSelectFloor}층 테마팩 선택 화면 (${detectedSlots.size}팩 인식)"
            )
        }

        // 4) 클리어 화면('전투 승리' / '우수 사원') 체크 -> 새 판 자동 초기화 트리거
        val mapText = mapDeferred.await()
        val victoryText = victoryDeferred?.await().orEmpty()
        val clearCheckText = "$mapText $victoryText"
        val isRunClear = clearCheckText.contains("전투 승리") ||
            clearCheckText.contains("전투승리") ||
            clearCheckText.contains("전투 패배") ||
            clearCheckText.contains("전투패배") ||
            clearCheckText.contains("우수 사원") ||
            clearCheckText.contains("우수사원") ||
            clearCheckText.contains("대미지 기여량")
        if (isRunClear) {
            cancelAll(shopDeferred, enterDeferred)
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
            cancelAll(shopDeferred)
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

        // 어느 분기에도 걸리지 않은 경우도 기록 대상 ('왜 오버레이가 안 뜨지' 추적용)
        DetectionResult(debugSummary = "인식된 화면 없음")
    }

    private fun cancelAll(vararg jobs: Deferred<*>?) {
        for (job in jobs) {
            job?.cancel()
        }
    }

    private suspend fun recognizeRect(
        source: Bitmap,
        rect: Rect,
        boostContrast: Boolean = false,
        customPaint: Paint? = null
    ): String {
        val prepared = prepareRoiForOcr(source, rect, boostContrast, customPaint) ?: return ""
        return try {
            val image = InputImage.fromBitmap(prepared.bitmap, 0)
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
            prepared.bitmap.recycle()
        }
    }

    private suspend fun recognizeTextBlocks(
        source: Bitmap,
        rect: Rect,
        boostContrast: Boolean = false
    ): List<Pair<String, Rect>> {
        val prepared = prepareRoiForOcr(source, rect, boostContrast) ?: return emptyList()
        val scale = prepared.scale
        return try {
            val image = InputImage.fromBitmap(prepared.bitmap, 0)
            suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (!cont.isActive) return@addOnSuccessListener
                        val out = mutableListOf<Pair<String, Rect>>()
                        for (block in result.textBlocks) {
                            val box = block.boundingBox
                            if (box != null && block.text.isNotBlank()) {
                                val mapped = Rect(
                                    rect.left + (box.left / scale).toInt(),
                                    rect.top + (box.top / scale).toInt(),
                                    rect.left + (box.right / scale).toInt(),
                                    rect.top + (box.bottom / scale).toInt()
                                )
                                out.add(block.text to mapped)
                            }
                            for (line in block.lines) {
                                val lbox = line.boundingBox ?: continue
                                if (line.text.isNotBlank()) {
                                    val mapped = Rect(
                                        rect.left + (lbox.left / scale).toInt(),
                                        rect.top + (lbox.top / scale).toInt(),
                                        rect.left + (lbox.right / scale).toInt(),
                                        rect.top + (lbox.bottom / scale).toInt()
                                    )
                                    out.add(line.text to mapped)
                                }
                            }
                        }
                        cont.resume(out)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
            }
        } finally {
            prepared.bitmap.recycle()
        }
    }

    private data class PreparedRoi(val bitmap: Bitmap, val scale: Float)

    /**
     * 단일 패스 ROI 크롭 + 그레이스케일(+선택적 대비 강조) + 최소 스케일링:
     * - 중간 cropped 비트맵 복사를 없애 메모리/시간 절감
     * - 기존 height < 220 → 2배(픽셀 4배) 확대를 height < 64 → 1.5배로 축소해 OCR 연산량 대폭 감소
     * - 그레이스케일 변환으로 배경색/화염·광원 노이즈 제거
     */
    private fun prepareRoiForOcr(
        source: Bitmap,
        rect: Rect,
        boostContrast: Boolean,
        customPaint: Paint? = null
    ): PreparedRoi? {
        val left = rect.left.coerceIn(0, source.width)
        val top = rect.top.coerceIn(0, source.height)
        val right = rect.right.coerceIn(left, source.width)
        val bottom = rect.bottom.coerceIn(top, source.height)
        val srcW = right - left
        val srcH = bottom - top
        if (srcW <= 1 || srcH <= 1) return null

        val scale = if (boostContrast && srcH < 64) 1.5f else 1.0f
        val outW = (srcW * scale).toInt().coerceAtLeast(1)
        val outH = (srcH * scale).toInt().coerceAtLeast(1)

        val out = runCatching { Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888) }.getOrNull()
            ?: return null
        val canvas = Canvas(out)
        val paint = customPaint ?: if (boostContrast) enhanceGrayscalePaint else grayscalePaint
        canvas.drawBitmap(source, Rect(left, top, right, bottom), Rect(0, 0, outW, outH), paint)
        return PreparedRoi(out, scale)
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
