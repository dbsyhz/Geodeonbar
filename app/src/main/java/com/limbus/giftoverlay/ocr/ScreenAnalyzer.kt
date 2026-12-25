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
import com.limbus.giftoverlay.data.IconMatcher
import com.limbus.giftoverlay.data.NameMatcher
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class ScreenAnalyzer(private val repository: PackRepository) {

    /**
     * 화면 종류. '판정 불가(UNKNOWN)'를 '맵이 아님'과 분리하는 것이 핵심이다.
     * 서비스는 UNKNOWN 에서 가시성을 바꾸지 않으므로 OCR 한 번 실패로 깜빡이지 않는다.
     */
    enum class ScreenKind {
        /** 어느 화면인지 못 알아봄 → 서비스는 현재 상태를 유지한다 */
        UNKNOWN,
        /** 'N층 탐사 중' 던전 맵 → 오버레이 표시 */
        DUNGEON_MAP,
        /** 상점·쉼터 → 오버레이 표시 */
        SHOP_OR_REST,
        /** 'N층 테마팩 선택' → 오버레이 숨김 + 계획한 팩에 황금 테두리 */
        PACK_SELECT,
        /** 노드 '입장' 버튼 → 가시성 유지 */
        NODE_ENTER,
        /** 전투 배치(인격 선택) 화면 → 오버레이 숨김 */
        BATTLE_SETUP,
        /** 던전 들어가기 전 덱 편성 화면 → 오버레이 숨김 + 인격 그림 보관 */
        DECK_SELECT,
        /** 이벤트·연출 화면(SKIP 버튼, 선택지) → 가시성 유지 */
        EVENT_SCENE,
        /** 전투 화면(TURN / IDENTITY SYNERGY) → 가시성 유지 */
        COMBAT,
        /** 로딩 화면(NOW LOADING) → 가시성 유지 */
        LOADING,
        /** 시작 기프트 관측 → 오버레이 숨김 */
        START_OBSERVE,
        /** 기프트 획득 팝업 → 가시성은 유지하고 획득만 반영 */
        GIFT_ACQUIRE,
        /** 'E.G.O 기프트 정보' 창(기프트를 눌러 설명만 본 것) → 가시성 유지, 획득 아님 */
        GIFT_INFO,
        /** 보유 기프트 목록 모달 → 가시성 유지, 일괄 동기화 */
        OWNED_LIST,
        /** 전투 승리·패배·우수 사원 → 새 판 자동 초기화 */
        RUN_CLEAR,

        /** 층 보스 클리어 후 보상 E.G.O 기프트 선택 화면 → 오버레이 표시 */
        REWARD_SELECT,
    }

    data class DetectedPackSlot(
        val packId: String,
        /** 다섯 칸 격자에 맞춘 칸 한가운데. 읽은 글자 중심이 아니다. */
        val centerXRatio: Float,
        /** 읽은 글자 중심이 그 칸 한가운데에 얼마나 붙어 있는지. 칸 너비 기준. */
        val columnOffset: Float
    )

    data class DetectionResult(
        val screen: ScreenKind = ScreenKind.UNKNOWN,
        val detectedFloor: Int? = null,
        val detectedPackId: String? = null,
        val visiblePackSlots: List<DetectedPackSlot> = emptyList(),
        /** 팩 선택 화면에서 카드는 있는데 이름을 못 읽은 칸 수(진단용) */
        val missedPackColumns: Int = 0,
        val newlyAcquiredGiftIds: Set<String> = emptySet(),
        /**
         * newlyAcquiredGiftIds 중 이름판 글자가 기프트 이름과 그대로 같은 것.
         * 두 번 읽기를 기다리지 않고 바로 받는다.
         */
        val exactGiftIds: Set<String> = emptySet(),
        val debugSummary: String = "",
        /** 이 프레임을 분석하는 데 걸린 시간과 OCR 횟수·시간(진단용) */
        val analyzeMs: Long = 0,
        val ocrCalls: Int = 0,
        val ocrMs: Long = 0
    )

    /**
     * 시험용. null 이 아니면 OCR 한 번마다 '영역: 읽은 글자' 를 쌓는다.
     * 인식 성적표(androidTest)가 틀린 장면의 원문을 보려고 쓴다. 앱은 쓰지 않는다.
     */
    var ocrTrace: MutableList<String>? = null

    /**
     * 시험용. null 이 아니면 OCR 한 번마다 실제로 넣은 그림(잘라내고 흑백·대비 처리한 것)과
     * 읽은 글자를 넘긴다. 비트맵은 호출이 끝나면 해제되므로 필요하면 안에서 복사한다.
     * 인식 성적표가 'OCR 이 왜 빈칸을 돌려주는지' 보려고 쓴다. 앱은 쓰지 않는다.
     */
    var ocrInputHook: ((rect: Rect, input: Bitmap, text: String) -> Unit)? = null

    private fun trace(rect: Rect, text: String, conf: String = "") {
        ocrTrace?.add("${rect.left},${rect.top} ${rect.width()}x${rect.height()}: '${text.replace("\n", "/").take(80)}'$conf")
    }

    /** 시험용: 줄마다 ML Kit 신뢰도(0~1). 값이 안 나오는 버전이면 비운다. */
    private fun confidenceOf(result: com.google.mlkit.vision.text.Text?): String {
        if (ocrTrace == null || result == null) return ""
        val lines = result.textBlocks.flatMap { it.lines }
        if (lines.isEmpty()) return ""
        return runCatching {
            " conf=[" + lines.joinToString(",") { l ->
                val els = l.elements.joinToString(" ") { e -> "%.2f".format(e.confidence) }
                "%.2f{%s}".format(l.confidence, els)
            } + "]"
        }.getOrDefault(" conf=없음")
    }

    private val recognizer = TextRecognition.getClient(
        KoreanTextRecognizerOptions.Builder().build()
    )

    private val floorRegex = Regex("""(\d{1,2})\s*층""")

    /** 상점·쉼터 화면에만 나오는 고유어. 한 번만 읽혀도 상점으로 본다. */
    private val SHOP_STRONG_KEYWORDS = listOf("상점", "쉼터", "합성", "새로고침", "인격 교체")

    /**
     * 이벤트 서사 본문에도 흔히 섞이는 일반어('강화 인간', '체력을 회복' 등).
     * shopPanel ROI 가 이벤트 대사창 위에 겹치므로, 이 단어 하나만으로는 상점이라 판단하지 않는다.
     */
    private val SHOP_WEAK_KEYWORDS = listOf("강화", "판매", "휴식", "회복")

    // '투' 는 이 글꼴에서 '루' 로 읽히곤 한다(008: '총전루/인원/…/전루 시작').
    private val BATTLE_SETUP_KEYWORDS = listOf(
        "전투 인원", "전투인원", "전투 시작", "전투시작", "선택 초기화", "선택초기화",
        "전루 인원", "전루인원", "전루 시작", "전루시작"
    )

    /** 덱 편성 화면 좌측 목록의 머리글. 다른 화면에는 나오지 않는다. */
    private val DECK_SELECT_KEYWORDS = listOf("편성")

    /** 전투 화면 좌상단에만 나오는 표기. 던전 맵 HUD 와 같은 ROI 에서 읽힌다. */
    private val COMBAT_KEYWORDS = listOf("TURN", "IDENTITY", "SYNERGY")

    /** 별 배경 위의 '탐사 중' 은 '람사 중'·'팀사 중' 으로 읽히곤 한다(인식 성적표). */
    private val EXPLORE_MISREAD = Regex("[람팀탑]\\s*사\\s*중")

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

    // ROI 밝기 분포에 맞춰 매번 값을 바꿔 쓰는 오토레벨 필터 (객체는 재사용)
    private val autoLevelPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val autoLevelMatrix = ColorMatrix()
    private var lumaRowBuf = IntArray(0)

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

    /**
     * 노랑·연두 이름판용. 이름판 글씨는 크림색(파랑 성분 150~200)이고, 노랑 판은
     * 파랑 성분이 40 안팎, 연두·주황·빨강 판은 0 에 가깝다. 밝기로 보면 노랑·연두 판과
     * 글씨가 둘 다 190~205 라 글자가 묻히지만, 파랑 성분만 보면 어두운 바탕에 밝은
     * 글씨로 또렷이 갈린다. (테스트 자료 실측: 검은 장부, 목이 뻑뻑 가슴살, 중지식 너클,
     * 달궈진 놋쇠, 생강꽃 가지) 파랑·하늘색 판은 바탕의 파랑 성분이 높아 맞지 않으므로
     * 첫 시도가 실패했을 때만 쓴다.
     */
    private val bluePlatePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val gain = 1.8f
        val offset = -50f
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0f, 0f, gain, 0f, offset,
                    0f, 0f, gain, 0f, offset,
                    0f, 0f, gain, 0f, offset,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    /**
     * 한 색 성분만 늘려 흑백으로 만드는 필터. [채널 * 2] 는 판이 어둡고 글자가 밝게,
     * [채널 * 2 + 1] 은 뒤집어 글자가 검게. 채널은 0 빨강, 1 초록, 2 파랑.
     * 이득·오프셋은 bluePlatePaint 와 같다.
     */
    private val channelPaints: List<Paint> = (0..2).flatMap { ch ->
        listOf(false, true).map { invert ->
            val row = FloatArray(5).also {
                it[ch] = if (invert) -1.8f else 1.8f
                it[4] = if (invert) 255f + 50f else -50f
            }
            Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(ColorMatrix(row + row + row + floatArrayOf(0f, 0f, 0f, 1f, 0f)))
            }
        }
    }

    /**
     * OCR 은 ML Kit 클라이언트 하나를 공유하므로 process() 호출이 내부에서 직렬 처리된다.
     * 따라서 async 로 띄워도 병렬이 되지 않으며, 조기 판정 시 cancel 해도 이미 큐에 들어간
     * 작업은 취소되지 않는다. 그래서 우선순위대로 '필요한 것만 순차로' 호출한다.
     * 가장 흔한 던전 맵 프레임은 OCR 6회 -> 4회로 줄고, 전투·상점 ROI 는 아예 돌지 않는다.
     */
    private var ocrCalls = 0
    private var ocrNanos = 0L

    suspend fun analyzeFrame(
        frame: Bitmap,
        safeLeft: Int,
        safeRight: Int,
        skipObsCheck: Boolean = false,
        /** 지금 층의 테마팩. 보유 목록에서 아이콘 후보를 좁히는 데 쓴다. */
        currentPackId: String? = null,
        /** 지금 층. 그 층에 나올 수 있는 기프트로 후보를 좁히는 데 쓴다. */
        currentFloor: Int? = null,
        /** 지금 난이도. 노말과 하드는 층마다 나오는 팩이 다르다. */
        difficulty: Difficulty = Difficulty.UNKNOWN,
        /** 직전 프레임과 화면이 달라 아직 움직이는 중인지(팝업이 열리는 중일 수 있다) */
        frameMoving: Boolean = false
    ): DetectionResult {
        ocrCalls = 0
        ocrNanos = 0L
        batchedText.clear()
        val t0 = System.nanoTime()
        val r = analyzeFrameInner(
            frame, safeLeft, safeRight, skipObsCheck, currentPackId, currentFloor, difficulty, frameMoving
        )
        updateCombatHold(frame, r)
        return r.copy(
            analyzeMs = (System.nanoTime() - t0) / 1_000_000,
            ocrCalls = ocrCalls,
            ocrMs = ocrNanos / 1_000_000
        )
    }

    private suspend fun analyzeFrameInner(
        frame: Bitmap,
        safeLeft: Int,
        safeRight: Int,
        skipObsCheck: Boolean,
        currentPackId: String?,
        currentFloor: Int?,
        difficulty: Difficulty,
        frameMoving: Boolean
    ): DetectionResult {
        val rois = ScreenLayoutCalculator.computeOcrRois(
            width = frame.width,
            height = frame.height,
            safeLeft = safeLeft,
            safeRight = safeRight
        )

        // 0) 보유 E.G.O 기프트 목록 모달: 주황 테두리 픽셀 검사로 먼저 걸러 OCR 비용을 아낀다
        // 보유 탭이 켜져 있고, 옆 세 탭은 모두 꺼져 있어야 한다. 탭을 바꾸는
        // 중간 프레임에서는 둘 다 빛나는 순간이 있는데, 그때 읽으면 '클리어
        // 보상'처럼 아직 얻지도 않은 기프트가 보유로 들어간다.
        if (isOwnedTabActive(frame, rois.ownedTabBox) &&
            !isOwnedTabActive(frame, rois.otherGiftTabsBox)
        ) {
            val listHeaderText = recognizeRect(frame, rois.giftListHeader)
            // 보유 목록 머리글에는 '보유 / 클리어 보상 / 현재 팩 한정 / 등장 가능' 탭 이름이
            // 같이 읽힌다. 보상 선택 화면도 고른 카드의 주황 테두리 때문에 위 탭 검사를
            // 통과하는데(인식 성적표), 그 머리글은 '획득 E.G.O 기프트' 카드 라벨이라
            // '획득' 이 들어 있고 탭 이름은 없다. 둘로 가른다.
            val looksLikeOwnedHeader = listHeaderText.contains("보유") &&
                (listHeaderText.contains("클리어") || listHeaderText.contains("한정") || listHeaderText.contains("등장")) &&
                !listHeaderText.contains("획득")
            if (looksLikeOwnedHeader) {
                val foundIds = mutableSetOf<String>()

                // '테마 팩 한정' 구역은 빈칸 없이 왼쪽 위부터 채워진다.
                // 빈 칸을 만나면 그 아래는 '통상' 구역이므로 더 보지 않는다.
                // 예전에는 끝까지 훑어서 통상 구역의 자리표시자가 0.83 까지 점수를 받았다.
                // 칸 자리는 목록이 맨 위에 멈춰 있을 때 기준이다. 창이 열리거나 목록을 굴리는
                // 중(화면이 움직이는 중)에는 칸 사이가 잘려 들어가 엉뚱한 기프트와 맞았다
                // (제보 15:22:30 '누군가 놓쳐버린 사원증', 차이=21. 보유 목록 동기화 줄은 모두
                // 멈춤=n 이었다). 보유는 지울 수 없으니 멈춘 화면에서만 칸 아이콘을 대조한다.
                for (slotRect in if (frameMoving) emptyList() else rois.themeGiftSlots) {
                    val slotBmp = runCatching {
                        Bitmap.createBitmap(frame, slotRect.left, slotRect.top, slotRect.width(), slotRect.height())
                    }.getOrNull() ?: continue
                    val blank: Boolean
                    val iconMatched: GiftData?
                    try {
                        blank = repository.isSlotBlank(slotBmp)
                        iconMatched = if (blank) null else
                            repository.matchOwnedIconByFloor(slotBmp, currentPackId, currentFloor, difficulty)
                    } finally {
                        slotBmp.recycle()
                    }
                    if (blank) break
                    if (iconMatched != null) foundIds.add(iconMatched.id)
                }

                // 왼쪽 위에 크게 뜬 '고른 기프트' 이름판. 크림색 글씨에 굵은 검은 테두리라,
                // 흑백으로 바꾸면 글자 속이 밝은 판과 같은 밝기가 되어 테두리만 남는다
                // (평등·낡은 도포·달궈진 놋쇠가 세 번 다 빈칸). 판 색에서 가장 약한 성분
                // (노랑·주황·빨강·연두는 파랑, 하늘색은 빨강)만 보면 판은 어둡고 글자는 밝다.
                // OCR 전처리 실험(보유 창 10장): 흑백 5장, 그 성분 반전 9장, 테두리를 뺀
                // 안쪽 10장. 이 순서로 읽고 맞춘 시도에서 멈춘다.
                val plateCh = plateWeakestChannel(frame, rois.giftListBody)
                for (attempt in 0 until 3) {
                    val bodyText = when {
                        plateCh < 0 -> when (attempt) {
                            0 -> recognizeRect(frame, rois.giftListBody, boostContrast = false)
                            1 -> recognizeRect(frame, rois.giftListBody, customPaint = bluePlatePaint)
                            else -> recognizeRect(frame, rois.giftListBody, boostContrast = true)
                        }
                        attempt == 0 -> recognizeRect(frame, rois.giftListBody, customPaint = channelPaints[plateCh * 2 + 1])
                        attempt == 1 -> recognizeRect(frame, innerPlate(rois.giftListBody), customPaint = channelPaints[plateCh * 2])
                        else -> recognizeRect(frame, rois.giftListBody, boostContrast = false)
                    }
                    val gift = repository.matchGiftFromOwnedList(bodyText, currentPackId, currentFloor, difficulty)
                    // 다른 기프트 이름과 글자가 똑같으면 그쪽이다(공용 '기쁜 봉제인형' 을 팩 기프트
                    // '슬픈 봉제인형' 으로 맞추지 않게).
                    val exactOther = if (gift != null && !isExactName(bodyText, gift))
                        repository.matchAnyGiftByName(bodyText)?.takeIf { it.second && it.first.id != gift.id }?.first
                    else null
                    if (exactOther != null) {
                        foundIds.add(exactOther.id)
                        break
                    }
                    if (gift != null) {
                        foundIds.add(gift.id)
                        break
                    }
                }

                // 보유 탭이 켜져 있고 머리글까지 읽혔으면 보유 목록 화면이 맞다.
                // 예전에는 기프트를 하나도 못 가리면 다음 검사로 흘려보내 '모름' 이
                // 됐다(인식 성적표: 7장). 보유는 더하기만 하므로 빈 결과도 안전하다.
                return DetectionResult(
                    screen = ScreenKind.OWNED_LIST,
                    newlyAcquiredGiftIds = foundIds,
                    debugSummary = if (foundIds.isEmpty()) "보유 목록 (가린 기프트 없음)"
                    else "보유 목록 동기화: ${describeIds(foundIds)}"
                )
            }
        }

        // 1) 기프트 획득 팝업 ('E.G.O 기프트를 획득했습니다.')
        //    맵 HUD 가 팝업 뒤로 비쳐 보일 수 있으므로 맵보다 반드시 먼저 확인한다.
        //
        //    먼저 픽셀로 본다. 팝업은 갈색 제목 띠와 단색 이름판이 늘 같은 자리에 있다.
        //    인식 성적표 124장 실측: 이름판에서 한 색이 차지하는 비율이 팝업 0.58 이상,
        //    다른 화면 0.36 이하. 제목 띠 갈색 비율은 팝업 0.58 이상, 다른 화면 0.53 이하.
        //    둘 다 넘으면 팝업으로 보고 머리글·제목 OCR(두 번)을 건너뛰고 이름판부터 읽는다.
        //    못 넘으면 예전처럼 글자로 확인한다.
        val popupPx = acquirePopupPixels(frame, rois)
        if (frameMoving && popupPx.titleBrown >= POPUP_TITLE_BROWN_MIN &&
            popupPx.plateFrac >= POPUP_PLATE_PARTIAL_MIN && popupPx.plateFrac < POPUP_PLATE_MIN
        ) {
            // 제목 띠는 보이는데 이름판이 아직 다 안 찼다: 팝업이 열리는 중이다.
            // 이 프레임에서 읽으면 거의 실패하고, 그동안 다 그려진 프레임을 놓친다.
            return DetectionResult(
                screen = ScreenKind.UNKNOWN,
                debugSummary = "획득 팝업 그리는 중 (판 ${"%.2f".format(popupPx.plateFrac)})"
            )
        }
        val pixelLooksPopup = popupPx.titleBrown >= POPUP_TITLE_BROWN_MIN && popupPx.plateFrac >= POPUP_PLATE_MIN
        // 기프트를 눌러 설명만 보는 'E.G.O 기프트 정보' 창은 획득 팝업과 틀·이름판이 똑같고
        // 제목만 다르다. 멈춘 화면은 제목을 안 읽어서, 정보만 본 기프트가 획득으로 들어갔다
        // (12월 진단: 정보 창 10장에서 안 얻은 기프트 5개가 기록에 남음).
        if (pixelLooksPopup && isGiftInfoTitle(frame, rois.acquireTitle)) {
            return DetectionResult(screen = ScreenKind.GIFT_INFO, debugSummary = "기프트 정보 창")
        }
        // 전투 중이면 OCR 없이 넘어간다. 팝업 기미가 조금이라도 있으면 그냥 끝까지 본다.
        if (!pixelLooksPopup && popupPx.plateFrac < POPUP_PLATE_PARTIAL_MIN && combatHoldMatches(frame)) {
            return DetectionResult(screen = ScreenKind.COMBAT, debugSummary = COMBAT_HOLD_SUMMARY)
        }
        if (!pixelLooksPopup) {
            // 팝업이 아니면 아래 순서대로 머리글을 하나씩 읽어 내려간다. 어느 화면에도 안 맞는
            // 프레임(전투 연출 등)은 8번, 상점은 6번 OCR 을 돌려 한 장에 300ms 가 들었다
            // (12/23 진단: 판 하나 동안 분석이 시간의 67% 를 차지, 그중 70% 가 그런 프레임).
            // OCR 한 번마다 드는 고정 비용이 커서, 읽을 칸들을 한 장에 세로로 붙여 한 번에 읽는다.
            // 붙이는 칸과 순서를 바꾸지 않는다. 그림이 달라지면 같은 칸도 글자가 다르게
            // 읽혀 판정이 바뀐다(칸을 줄이거나 순서를 바꿔 봤더니 전투 배치·지도 팩이 틀렸다).
            val keys = mutableListOf(
                OcrKey(rois.acquireHeader, true, null),
                OcrKey(rois.packSelectHeader, true, null),
                OcrKey(rois.mapFloorPack, true, null),
                OcrKey(rois.shopHeader, true, null),
                OcrKey(rois.shopPanel, true, null),
                OcrKey(rois.deckHeader, true, null)
            )
            if (skipObsCheck) {
                keys += OcrKey(rois.enterButton, true, null)
                keys += OcrKey(rois.victoryHeader, false, redGoldBoostPaint)
            } else {
                keys += OcrKey(rois.obsHeader, false, null)
            }
            prefetchBatch(frame, keys)
        }
        // 움직이는 화면에서는 픽셀만 믿지 않는다. 전투·컷신(불길 배경, 떠다니는 기프트 이름)이
        // 갈색 띠·단색 판 기준을 넘어 팝업으로 잡히고, 이름판 자리에 뜬 전투 글자나 아이콘으로
        // 기프트가 들어갔다(진단 21:08~22:16, 후보 185장 중 13장이 전투·컷신, 6개가 기록에 남음).
        // 진짜 팝업도 열리는 동안 움직이므로, 그때는 제목 띠를 한 번 읽어 문장을 확인한다.
        var titleProbe = ""
        val pixelPopup = pixelLooksPopup && (!frameMoving || run {
            titleProbe = recognizeRect(frame, rois.acquireTitle, boostContrast = true)
            hasAcquireSentence(titleProbe)
        })
        val acqHeaderText = if (pixelPopup) "" else recognizeRect(frame, rois.acquireHeader, boostContrast = true)
        val isAcquirePopup = pixelPopup || looksLikeAcquireHeader(acqHeaderText)
        if (isAcquirePopup) {
            // 팝업은 보상 선택 화면 위에 겹쳐 뜬다. 그래서 넓은 머리글 ROI 에는
            // 뒤에 깔린 카드의 '획득 E.G.O 기프트' 라벨이 같이 들어오고,
            // 그것만으로 looksLikeRewardSelect 가 성립한다. 제목 한 글자만
            // 잘못 읽혀도 팝업이 보상 선택 화면으로 넘어가 이름을 안 읽는다.
            //
            // 그래서 제목 띠만 따로 한 번 더 읽는다. 단색 띠 위 굵은 글씨라
            // 뒷배경이 섞이지 않아 훨씬 잘 읽힌다. 둘 중 하나만 문장을 잡아도
            // 팝업으로 본다.
            val titleText = if (pixelPopup) "" else titleProbe.ifEmpty { recognizeRect(frame, rois.acquireTitle, boostContrast = true) }
            val isPopupSentence = pixelPopup || hasAcquireSentence(titleText) || hasAcquireSentence(acqHeaderText)

            // 층 보스 보상 선택 화면은 카드마다 '획득 E.G.O 기프트' 라벨을 달고 있어
            // 같은 ROI 에 그대로 걸린다. 여기서 이름을 읽으면 아직 고르지도 않은
            // 기프트가 획득 처리된다. 팝업 문장이 읽히면 팝업이 우선이다.
            if (!isPopupSentence && looksLikeRewardSelect(acqHeaderText)) {
                return DetectionResult(
                    screen = ScreenKind.REWARD_SELECT,
                    debugSummary = "보상 기프트 선택 화면 | 제목읽기='${titleText.take(40)}' 머리글='${acqHeaderText.take(60)}'"
                )
            }

            val foundIds = mutableSetOf<String>()
            val exactIds = mutableSetOf<String>()
            var via = if (pixelPopup) "픽셀 " else ""

            // (1) 이름 플레이트. 단색 배경 위 흰 굵은 글씨라 가장 잘 읽히고,
            //     뒤에 깔린 선택 카드의 글자가 섞이지 않아 오등록이 없다.
            // 이름판은 단색 판 위에 어두운 테두리를 두른 크림색 글씨다. 노랑·연두
            // 판은 밝기가 글씨와 거의 같아(190~205) 대비 보정으로는 글자가 묻는다.
            // 그래서 못 맞추면 파랑 성분만 뽑아 한 번, 그래도 안 되면 보정 없이 한 번
            // 더 읽는다. 맞춘 시도에서 멈춘다.
            //
            // 판 색을 픽셀로 알면 순서를 바꾼다. 노랑(색상 36)·연두(60) 판은 첫 시도가
            // 거의 늘 실패하므로(달궈진 놋쇠, 굴레, 백자연적 등) 파랑 성분부터 읽는다.
            val brightPlate = popupPx.plateFrac >= POPUP_PLATE_MIN &&
                popupPx.plateHue in BRIGHT_PLATE_HUE_MIN..BRIGHT_PLATE_HUE_MAX
            // 보유 창 이름판과 같은 수를 먼저 쓴다. 판 색에서 가장 약한 성분만 보면 판은
            // 어둡고 크림색 글자는 밝다(노랑·주황·연두는 파랑, 하늘색은 빨강). 하늘색 판은
            // 파랑 성분 필터로는 판과 글자가 같이 밝아서 '평등' 을 '담요' 로, 노랑 판도
            // 두 줄 이름(강제 얽힘 시퀀스 장치)을 똑같이는 못 읽었다(12/22 진단 9장).
            val plateCh = plateWeakestChannel(frame, rois.acquireNamePlate)
            // 10: 약한 성분 반전(글자 검게), 11: 테두리 뺀 안쪽 약한 성분, 0·1·2: 예전 수
            val attempts = mutableListOf<Int>()
            if (plateCh >= 0) attempts += listOf(10, 11)
            attempts += if (brightPlate) listOf(1, 0, 2) else listOf(0, 1, 2)
            val plateTries = mutableListOf<String>()
            // 맞췄지만 이름과 똑같이 읽지 못했으면 남은 수로 한 번 더 읽어 본다. 똑같이 읽으면
            // 이 한 장으로 확정되어 두 번째 장을 기다리지 않는다. 똑같은 것이 끝내 없으면 처음
            // 맞춘 것을 쓴다(그때는 예전처럼 두 번 읽어야 받는다).
            var fuzzy: Triple<String, Int, Boolean>? = null   // id, 몇 번째 시도, 전체 목록에서 찾았나
            var extraTries = 0
            for ((n, attempt) in attempts.withIndex()) {
                if (fuzzy != null && extraTries >= 1) break
                if (fuzzy != null) extraTries++
                val text = when (attempt) {
                    10 -> recognizeRect(frame, rois.acquireNamePlate, customPaint = channelPaints[plateCh * 2 + 1])
                    11 -> recognizeRect(frame, innerPlate(rois.acquireNamePlate), customPaint = channelPaints[plateCh * 2])
                    0 -> recognizeRect(frame, rois.acquireNamePlate, boostContrast = true)
                    1 -> recognizeRect(frame, rois.acquireNamePlate, customPaint = bluePlatePaint)
                    else -> recognizeRect(frame, rois.acquireNamePlate, boostContrast = false)
                }
                plateTries += text
                val gift = repository.matchGiftFromOcr(text, currentPackId, currentFloor, difficulty)
                val packHit = gift?.let { it.id to isExactName(text, it) }
                // 팩 기프트에 비슷하게만 맞았는데 다른 기프트 이름과 글자가 똑같으면 그쪽이 맞다.
                // '기쁜 봉제인형'(공용)을 그대로 읽고도 한 글자 차이인 팩 기프트 '슬픈 봉제인형'
                // 으로 받았다(12/22 진단).
                val anyHit = if (packHit == null || !packHit.second)
                    repository.matchAnyGiftByName(text)?.let { (g, exact) -> g.id to exact } else null
                val hit: Pair<String, Boolean>? = when {
                    anyHit != null && anyHit.second -> anyHit
                    packHit != null -> packHit
                    else -> anyHit
                }
                val fromAll = hit != null && hit.first != gift?.id
                if (hit == null) continue
                if (hit.second) {
                    foundIds.clear()
                    foundIds.add(hit.first)
                    exactIds.add(hit.first)
                    via += (if (n == 0) "이름" else "이름(${n + 1}차)") + (if (fromAll) "(전체)" else "") + "·확정"
                    fuzzy = null
                    break
                }
                if (fuzzy == null) fuzzy = Triple(hit.first, n, fromAll)
            }
            fuzzy?.let { (id, n, fromAll) ->
                foundIds.add(id)
                via += (if (n == 0) "이름" else "이름(${n + 1}차)") + if (fromAll) "(전체)" else ""
                // 상점에서 산 팝업은 한 장만 보이고 닫히곤 한다. 두 번째 장을 기다리면 놓치므로
                // (12/24 진단: 닳고 닳은 숫돌 등 3개), 근거가 하나 더 있으면 이 한 장으로 확정한다.
                val gift = repository.resolveGift(id)
                val all = repository.allGiftsForNameMatch()
                if (gift != null && plateTries.any { NameMatcher.isNearExact(gift, all, it) }) {
                    exactIds.add(id)
                    via += "·한 글자 차이 확정"
                } else {
                    // 짧거나 더 많이 틀린 이름은 팝업 그림까지 그 기프트일 때만.
                    val score = runCatching { repository.popupArtScore(frame, rois.acquireIconArt, id) }.getOrNull()
                    if (score != null && score >= IconMatcher.POPUP_ART_MIN) {
                        exactIds.add(id)
                        via += "·그림 확정"
                    }
                    via += " 그림=" + (score?.let { "%.2f".format(it) } ?: "없음")
                }
            }
            val plateText = plateTries.joinToString(" / ") { it.replace("\n", " ").trim() }

            // (2) 넓은 영역을 훑던 폴백은 없앴다. 그 영역은 팝업 뒤에 깔린 선택
            //     카드와 설명 문단까지 덮는데, 이름 맞추기는 글자 더미 안에
            //     이름이 부분 문자열로 들어 있기만 하면 그대로 확정해 버린다.
            //     한 판 치 기록에서 이 경로로 3개를 잡았고 그 중 2개가, 고정
            //     기프트가 아예 없는 1층 팩에 박힌 오독이었다.

            // (3) 이름이 끝내 안 읽히면 팝업 중앙 아이콘을 직접 대조한다.
            //     지금 층의 팩을 알고 있으면 그 팩 것부터 느슨한 기준으로 본다.
            //     265개 전체를 엄격한 기준으로 보는 것보다 훨씬 잘 걸린다.
            if (foundIds.isEmpty()) {
                matchIconInRect(frame, rois.acquireIcon, currentPackId, currentFloor, difficulty)?.let {
                    foundIds.add(it.id)
                    via = "아이콘"
                }
            }

            if (foundIds.isNotEmpty()) {
                return DetectionResult(
                    screen = ScreenKind.GIFT_ACQUIRE,
                    newlyAcquiredGiftIds = foundIds,
                    exactGiftIds = exactIds,
                    debugSummary = "획득 감지: ${foundIds.size}개 ($via)" +
                        // 똑같이 못 읽은 것은 무엇으로 읽혔는지 남긴다(놓친 까닭을 로그로 알 수 있게)
                        (if (fuzzy != null) " | 이름판='$plateText'" else "")
                )
            }

            // 팝업 문장까지 읽혔는데 무엇인지만 못 가려냈다면, 적어도 팝업이
            // 떠 있다는 것은 알려 준다. 서비스가 곧바로 다시 보게 하기 위해서다.
            // 예전에는 여기서 그냥 흘려보내 맵으로 판정됐고, 그러면 다음 검사가
            // 2초 뒤라 그 사이에 팝업이 닫히면 영영 놓쳤다.
            if (isPopupSentence) {
                return DetectionResult(
                    screen = ScreenKind.GIFT_ACQUIRE,
                    // 이름을 못 읽은 것인지, 읽었는데 못 맞춘 것인지 가르려면
                    // 읽은 원문이 있어야 한다. 실패했을 때만 남긴다.
                    debugSummary = "획득 팝업이나 이름·아이콘 모두 못 읽음" +
                        " | 이름판='${plateText.take(90)}'" +
                        " | 팩=${currentPackId ?: "없음"}"
                )
            }
        }

        // 2) 시작 기프트 관측 화면 (1층 진입 전에만 수행)
        if (!skipObsCheck) {
            val obsHeaderText = recognizeRect(frame, rois.obsHeader)
            // '선택한 E.G.O 기프트' 는 '기프르' 처럼 끝 글자가 틀리게 읽히곤 한다.
            if (obsHeaderText.contains("선택한") &&
                (obsHeaderText.contains("기프") || obsHeaderText.contains("E.G", ignoreCase = true))
            ) {
                val foundIds = mutableSetOf<String>()
                val foundNames = mutableListOf<String>()
                for (slotRect in rois.obsSlots) {
                    val slotText = recognizeRect(frame, slotRect)
                    val firstLine = slotText.lines().firstOrNull().orEmpty()
                    val matched = repository.matchGiftFromOcr(firstLine, currentPackId, currentFloor, difficulty)
                        ?: repository.matchGiftFromOcr(slotText, currentPackId, currentFloor, difficulty)
                    if (matched != null && foundIds.add(matched.id)) {
                        foundNames.add(matched.name)
                    }
                }
                // 아직 아무것도 안 골랐어도 관측 화면이라는 것은 알린다.
                // 루트에서 고른 관측 기프트를 이 화면 오른쪽 패널에 띄우기 위해서다.
                return DetectionResult(
                    screen = ScreenKind.START_OBSERVE,
                    newlyAcquiredGiftIds = foundIds,
                    debugSummary = if (foundIds.isEmpty()) "관측 화면" else
                        "시작 관측 기프트 ${foundIds.size}개 등록 [" + foundNames.joinToString(", ") + "]"
                )
            }
        }

        // 3) 테마팩 선택 화면 ('N층 테마팩 선택') -> 화면에 뜬 각 팩 이름과 X 좌표까지 인식
        val packHeaderText = recognizeRect(frame, rois.packSelectHeader, boostContrast = true)
        val packSelectFloor = floorRegex.find(packHeaderText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
        // '3층 테마팩 관측' 창도 같은 자리에 같은 말머리를 단다. '테마팩' 만 보고
        // 통과시키면 관측 창 위에도 황금 테두리가 뜨고, 그 창을 닫을 때까지 남는다.
        // 선택 화면은 '선택', 관측 창은 '관측' 이므로 둘로 가른다.
        val isPackObserve = packHeaderText.contains("관측")
        if (packSelectFloor != null && !isPackObserve && packHeaderText.contains("선택")) {
            val gf = ScreenLayoutCalculator.GameFrame(frame.width, frame.height)
            val stripRect = Rect(
                0,
                (gf.h * 0.58f + gf.center).toInt().coerceIn(0, frame.height - 2),
                frame.width,
                (gf.h * 0.77f + gf.center).toInt().coerceIn(1, frame.height)
            )
            val blocks = recognizeTextBlocks(frame, stripRect, boostContrast = true)

            // 카드 장수는 가호에 따라 달라진다. 간격은 그대로지만 홀수 장이면
            // 한 장이 화면 한가운데, 짝수 장이면 가운데가 비고 반 칸씩 벌어진다.
            // 이름을 못 알아본 카드도 자리는 알려 주므로, 읽은 글자 전부를
            // 써서 어느 쪽인지 먼저 가린다.
            val bannerCenters = blocks
                .filter { it.first.trim().length >= 2 }
                .map { it.second.exactCenterX() }
            val halfPhase = ScreenLayoutCalculator.packGridHalfPhase(
                bannerCenters, frame.width, frame.height
            )

            val detectedSlots = mutableListOf<DetectedPackSlot>()
            val seenIds = mutableSetOf<String>()
            val takenColumns = mutableSetOf<Float>()
            fun addSlots(found: List<Pair<String, Rect>>, laterPass: Boolean) {
                for ((text, boxInFrame) in found) {
                    val matched = repository.matchPackFromOcr(text, packSelectFloor, difficulty)
                        ?: (if (laterPass) repository.matchPackByPrefix(text, packSelectFloor) else null)
                        ?: continue
                    if (matched.packId in seenIds) continue
                    val cxPx = boxInFrame.exactCenterX()
                    val center = ScreenLayoutCalculator.packSnapCenterRatio(
                        cxPx, frame.width, frame.height, halfPhase
                    )
                    // 다시 읽은 글자는 빈 칸에만 쓴다. 이미 이름을 맞춘 칸을 다른 팩으로 덮지 않는다.
                    if (laterPass && center in takenColumns) continue
                    seenIds.add(matched.packId)
                    takenColumns.add(center)
                    detectedSlots.add(
                        DetectedPackSlot(
                            packId = matched.packId,
                            centerXRatio = center,
                            columnOffset = ScreenLayoutCalculator.packSnapOffset(
                                cxPx, frame.width, frame.height, halfPhase
                            )
                        )
                    )
                }
            }
            addSlots(blocks, laterPass = false)
            // 카드 이름은 카드마다 색과 글꼴이 달라서 흑백 한 번으로는 못 읽는 카드가 있다.
            // 파란 그림 위 파란 테 글자(블랙 컨슈머), 빨간 그림 위 빨간 글자(20번구의 기적
            // BokGak)는 흑백으로 바꾸면 바탕과 밝기가 같아져 통째로 사라졌다(12/22).
            // 다섯 장을 다 못 맞췄으면 색을 살린 그림, 가장 약한 색 채널 그림으로 한 번씩 더 읽는다.
            // 팩 선택 화면에서만, 빈 칸이 있을 때만 돈다.
            // 카드는 가운데를 기준으로 좌우 대칭으로 놓이므로, 글자가 보인 가장 바깥 칸까지가
            // 카드가 있는 칸이다. 그 안에 이름을 못 맞춘 칸이 있을 때만 다시 읽는다. 예전에는
            // 다섯 장을 다 못 맞추면 늘 띠 전체를 두 번 더 읽어서, 세 장·네 장짜리 화면은
            // 매 프레임 0.4초가 들었다(12/23 진단). 칸만 잘라 붙여 읽어 봤더니 글자를 못 읽었다.
            if (missingPackColumns(frame, blocks, takenColumns, halfPhase).isNotEmpty()) {
                addSlots(recognizeTextBlocks(frame, stripRect, customPaint = plainPaint), laterPass = true)
                if (missingPackColumns(frame, blocks, takenColumns, halfPhase).isNotEmpty()) {
                    addSlots(recognizeWeakestChannelStrip(frame, stripRect), laterPass = true)
                }
                // 장기 전투 팩은 이름 위에 청록 빗금(82,164,158)이 겹친다. 어두운 빨강
                // 글자(거미집 : 엄지, 136,57,60)는 위 세 그림에서 모두 빗금보다 어두워
                // '0쩝멤지' 로 읽혔다(12/25 02:51). 빨강 성분만 보면 글자가 빗금보다 밝다.
                if (missingPackColumns(frame, blocks, takenColumns, halfPhase).isNotEmpty()) {
                    addSlots(recognizeTextBlocks(frame, stripRect, customPaint = channelPaints[0]), laterPass = true)
                }
            }
            val missed = missingPackColumns(frame, blocks, takenColumns, halfPhase).size
            return DetectionResult(
                screen = ScreenKind.PACK_SELECT,
                detectedFloor = packSelectFloor,
                visiblePackSlots = detectedSlots,
                missedPackColumns = missed,
                debugSummary = "${packSelectFloor}층 테마팩 선택 화면 " +
                    "(${detectedSlots.size}팩 인식, 글자 ${bannerCenters.size}개, " +
                    (if (halfPhase) "짝수 장 배치" else "홀수 장 배치") + ")" +
                    // 못 읽은 카드가 있으면 읽은 것을 적어 어느 팩인지 가릴 수 있게 한다
                    (if (missed > 0) " | 못 읽은 칸 ${missed}개, 읽은 팩=" +
                        detectedSlots.sortedBy { it.centerXRatio }
                            .joinToString(",") { repository.getPackById(it.packId)?.packName ?: it.packId }
                    else "")
            )
        }

        // 3-1) 이벤트 선택지 화면: 우측 패널 제목이 '선택지'.
        //      위 팩 선택 ROI 가 같은 가로 띠를 이미 덮으므로 OCR 을 더 돌리지 않는다.
        //      (victoryHeader 의 붉은/금색 강조 필터로는 브라스 바까지 함께 흰색으로 날아가 읽히지 않는다)
        if (skipObsCheck && packHeaderText.contains("선택지")) {
            return eventSceneResult(frame, rois, currentPackId, currentFloor, difficulty, frameMoving)
        }

        // 4) 화면 우하단 버튼 영역 한 번으로 '노드 입장'과 '전투 배치'를 함께 가른다.
        //    둘 다 던전 맵 위에 겹쳐 뜨므로 맵보다 먼저 확인해야 한다.
        if (skipObsCheck) {
            val enterText = recognizeRect(frame, rois.enterButton, boostContrast = true)
            // 전투 배치(인격 선택) 화면: '총 전투 인원 N / 12' 와 '전투 시작' 이 같은 자리에 있다
            if (BATTLE_SETUP_KEYWORDS.any { enterText.contains(it) }) {
                return DetectionResult(
                    screen = ScreenKind.BATTLE_SETUP,
                    debugSummary = "전투 배치 화면"
                )
            }
            // 로딩 화면: 같은 자리에 'NOW LOADING...' 과 진행 바가 뜬다
            if (enterText.contains("LOADING", ignoreCase = true)) {
                return DetectionResult(
                    screen = ScreenKind.LOADING,
                    debugSummary = "로딩 화면"
                )
            }
            // 이벤트·연출 화면: 같은 자리에 'SKIP' 버튼이 크게 뜬다.
            // 판정을 굴린 뒤 결과 화면은 SKIP 대신 '돌아가기' 다(048, 124).
            if (enterText.contains("SKIP", ignoreCase = true) || enterText.contains("돌아가기")) {
                return eventSceneResult(frame, rois, currentPackId, currentFloor, difficulty, frameMoving)
            }
            if (enterText.contains("입장")) {
                return DetectionResult(
                    screen = ScreenKind.NODE_ENTER,
                    debugSummary = "노드 입장 화면"
                )
            }
        }

        // 5) 던전 맵 ('N층 탐사 중' + 테마팩 이름). 여기서 끝나면 전투·상점 ROI 는 돌지 않는다.
        val mapText = recognizeRect(frame, rois.mapFloorPack, boostContrast = true)
        // 전투 화면은 같은 자리에 'TURN n' 과 'IDENTITY SYNERGY' 가 뜬다.
        // 맵 판정보다 먼저 걸러야 한다.
        if (COMBAT_KEYWORDS.any { mapText.contains(it, ignoreCase = true) }) {
            return DetectionResult(
                screen = ScreenKind.COMBAT,
                debugSummary = "전투 화면"
            )
        }
        if (isRunClearText(mapText)) {
            return DetectionResult(
                screen = ScreenKind.RUN_CLEAR,
                debugSummary = "클리어 화면 감지 (새 판 자동 초기화)"
            )
        }
        val parsedFloor = floorRegex.find(mapText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..15 }
        // 층을 함께 넘겨 그 층에 나올 수 없는 팩은 후보에서 뺀다.
        val parsedPack = repository.matchPackFromOcr(mapText, parsedFloor, difficulty)
        if (mapText.contains("탐사") || EXPLORE_MISREAD.containsMatchIn(mapText) || (parsedFloor != null && parsedPack != null)) {
            // 보유 판정은 '보유' 탭이 선택된 E.G.O 기프트 목록에서만 한다.
            // 좌상단 기프트 바를 아이콘 대조하던 방식은 오탐이 있어 제거했다.
            return DetectionResult(
                screen = ScreenKind.DUNGEON_MAP,
                detectedFloor = parsedFloor,
                detectedPackId = parsedPack?.packId,
                debugSummary = if (parsedPack == null) {
                    // 팩이 안 잡힌 원인을 가리기 위해 읽은 원문을 함께 남긴다.
                    // 원문이 비어 있으면 ROI/전처리 문제, 글자가 보이면 매칭 문제다.
                    "${parsedFloor ?: "?"}층 · 팩 미인식 | OCR=\"${mapText.replace("\n", " ").trim().take(60)}\""
                } else {
                    "${parsedFloor ?: "?"}층 · ${parsedPack.packName}"
                }
            )
        }

        // 6) 전투 승리/패배/우수 사원 -> 새 판 자동 초기화
        if (skipObsCheck) {
            val victoryText = recognizeRect(frame, rois.victoryHeader, customPaint = redGoldBoostPaint)
            if (isRunClearText(victoryText)) {
                return DetectionResult(
                    screen = ScreenKind.RUN_CLEAR,
                    debugSummary = "클리어 화면 감지 (새 판 자동 초기화)"
                )
            }
        }

        // 7) 상점·쉼터
        // '특별한 상점' 제목은 어두운 배경 위 붉은 글씨라 대비 보정 없이는 거의 읽히지 않는다
        val shopText = recognizeRect(frame, rois.shopHeader, boostContrast = true)
        // 판 시작 전 '시지프 별의 가호' 화면은 가호 설명에 '상점', '새로고침', '합성' 이
        // 잔뜩 들어 있어 상점으로 잡혔다. 왼쪽 위 제목에 '가호' 가 보이면 상점이 아니다.
        if (shopText.contains("가호")) {
            return DetectionResult(screen = ScreenKind.UNKNOWN, debugSummary = "별의 가호 화면")
        }
        // 승리 화면에 '우수 사원' 패널이 붙으면 그 글씨가 이 영역에 들어온다
        // (폴드 실측). 위 승리 글씨를 놓쳤어도 여기서 잡는다.
        if (skipObsCheck && isRunClearText(shopText)) {
            return DetectionResult(
                screen = ScreenKind.RUN_CLEAR,
                debugSummary = "클리어 화면 감지 (새 판 자동 초기화)"
            )
        }
        var shopHaystack = "$shopText $packHeaderText $mapText"
        if (!hasShopEvidence(shopHaystack)) {
            // 제목이 실패하면 좌측 버튼 군집('기프트 강화 / 합성 / 판매')을 본다.
            // 밝은 글씨라 이쪽이 가장 안정적이다.
            shopHaystack += " " + recognizeRect(frame, rois.shopPanel, boostContrast = true)
        }
        if (hasShopEvidence(shopHaystack)) {
            return DetectionResult(
                screen = ScreenKind.SHOP_OR_REST,
                debugSummary = "상점/쉼터 화면"
            )
        }

        // 5) 덱 편성 화면. 던전 밖이라 위 분기에 걸릴 일이 없으므로 맨 끝에서만
        //    확인한다. 매 프레임 OCR 을 한 번 더 돌리지 않기 위해서다.
        val deckText = recognizeRect(frame, rois.deckHeader, boostContrast = true)
        if (DECK_SELECT_KEYWORDS.any { deckText.contains(it) }) {
            return DetectionResult(
                screen = ScreenKind.DECK_SELECT,
                debugSummary = "덱 편성 화면"
            )
        }

        // 어느 분기에도 걸리지 않음. 서비스는 이 결과로 가시성을 바꾸지 않는다.
        // 진단 기록에서 무슨 화면이었는지 가릴 수 있게 읽은 글자를 짧게 남긴다
        // (덱 편성 화면을 못 알아본 판이 있었는데 원인을 볼 수 없었다).
        fun clip(t: String) = t.replace("\n", " ").trim().take(24)
        return DetectionResult(
            debugSummary = "인식된 화면 없음 | 편성칸=\"${clip(deckText)}\" 지도칸=\"${clip(mapText)}\"" +
                " 머리칸=\"${clip(packHeaderText)}\""
        )
    }

    /**
     * 화면 한가운데의 평균 밝기(0~255).
     *
     * 덱 편성 화면에서 '확인' 을 누르면 '권장 레벨보다 낮습니다' 확인창이
     * 카드 위에 겹쳐 뜬다. 그 창의 밝은 판이 가운데 카드들을 덮어 버리는데,
     * 창이 떠 있어도 왼쪽의 '편성' 머리글은 그대로 보여서 같은 화면으로
     * 읽힌다. 그래서 글자가 아니라 가운데가 덮였는지로 가린다.
     *
     * 2340x1080 실측: 깨끗한 덱 편성은 이 자리가 카드 사이 어두운 틈이라
     * 37, 확인창이 뜨면 밝은 판이 앉아 139 다. 네 배 가까이 벌어진다.
     */
    fun centerPanelLuma(frame: Bitmap): Int {
        val x0 = (frame.width * 0.42f).toInt().coerceIn(0, frame.width - 2)
        val x1 = (frame.width * 0.58f).toInt().coerceIn(x0 + 1, frame.width)
        val gf = ScreenLayoutCalculator.GameFrame(frame.width, frame.height)
        val y0 = (gf.h * 0.30f + gf.center).toInt().coerceIn(0, frame.height - 2)
        val y1 = (gf.h * 0.48f + gf.center).toInt().coerceIn(y0 + 1, frame.height)
        val stepX = ((x1 - x0) / 32).coerceAtLeast(1)
        val stepY = ((y1 - y0) / 32).coerceAtLeast(1)
        var sum = 0L
        var count = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                val p = frame.getPixel(x, y)
                sum += ((p shr 16 and 0xFF) * 299 +
                    (p shr 8 and 0xFF) * 587 +
                    (p and 0xFF) * 114) / 1000
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0 else (sum / count).toInt()
    }

    /**
     * 덱 편성 화면의 인격 카드 12장을 6칸씩 두 줄로 모아 한 장으로 만든다.
     * 하단 인격 바(칸당 53x48)와 달리 칸당 212x207 이 나온다.
     */
    fun cropDeckGrid(frame: Bitmap): Bitmap? {
        val rects = (0 until ScreenLayoutCalculator.PARTY_SLOT_COUNT).map {
            ScreenLayoutCalculator.deckCardRect(it, frame.width, frame.height) ?: return null
        }
        val cellW = rects[0].width()
        val cellH = rects[0].height()
        val cols = ScreenLayoutCalculator.DECK_CARD_COLUMNS
        val rows = (rects.size + cols - 1) / cols
        val out = runCatching {
            Bitmap.createBitmap(cellW * cols, cellH * rows, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        rects.forEachIndexed { i, r ->
            val dst = Rect(
                (i % cols) * cellW, (i / cols) * cellH,
                (i % cols + 1) * cellW, (i / cols + 1) * cellH
            )
            canvas.drawBitmap(frame, r, dst, paint)
        }
        return out
    }

    /** 진짜 획득 팝업은 'E.G.O 기프트를 획득했습니다.' 라는 문장이다. */
    /**
     * 팝업 제목 'E.G.O 기프트를 획득했습니다.' 가 보이는지. OCR 은 이 제목을
     * 'E.G.0 기프르를', 'GO기프E' 처럼 한두 글자씩 틀리게 읽곤 해서, 예전처럼
     * '기프트' 나 'E.G.O' 가 통째로 맞아야 인정하면 제목이 또렷한데도 놓쳤다
     * (인식 성적표: 상점 위 팝업 4장이 상점으로 판정됨).
     * 그래서 '획득했'·'했습니다' 문장이 있거나, '획득' 과 함께 '기프'·'EG'
     * 조각만 있어도 팝업 후보로 본다. 보상 선택 화면의 '획득 E.G.O 기프트'
     * 라벨도 여기 걸리지만, 바로 뒤에서 제목 띠를 다시 읽어 가른다.
     */
    private fun looksLikeAcquireHeader(headerText: String): Boolean {
        if (hasAcquireSentence(headerText)) return true
        val flat = headerText.replace(" ", "").replace(".", "").uppercase()
        if (!flat.contains("획득")) return false
        return flat.contains("기프") || flat.contains("EG") || flat.contains("E6")
    }

    private fun hasAcquireSentence(headerText: String): Boolean {
        val flat = headerText.replace(" ", "")
        return flat.contains("획득했") || flat.contains("했습니다")
    }

    /**
     * 보상 선택 화면의 라벨은 '획득 E.G.O 기프트' 라 '획득' 이 앞에 오고,
     * 카드 수만큼 반복된다. 팝업 문장에서는 둘 다 일어나지 않는다.
     */
    private fun looksLikeRewardSelect(headerText: String): Boolean {
        val flat = headerText.replace(" ", "").replace(".", "").uppercase()
        if (flat.contains("획득EGO") || flat.contains("획득EG0")) return true
        return Regex("기프트").findAll(flat).count() >= 2
    }

    /**
     * 상점 판정. 고유어 하나면 충분하고, 일반어는 2개 이상 함께 읽혀야 인정한다.
     * shopPanel ROI 가 이벤트 대사창과 겹쳐서, '강화 인간' 같은 서사 문장 하나로
     * 상점이 되어 버리면 이벤트 화면에서 오버레이가 켜진다.
     */
    private fun hasShopEvidence(text: String): Boolean {
        if (SHOP_STRONG_KEYWORDS.any { text.contains(it) }) return true
        return SHOP_WEAK_KEYWORDS.count { text.contains(it) } >= 2
    }

    /** 로그용: 어떤 기프트가 잡혔는지 이름으로 보여준다 (오탐 추적용). */
    private fun describeIds(ids: Set<String>): String {
        if (ids.isEmpty()) return "0개"
        val names = ids.mapNotNull { id ->
            repository.getAllPacks().firstNotNullOfOrNull { p -> p.gifts.firstOrNull { it.id == id }?.name }
        }
        val shown = names.take(4).joinToString(", ")
        return if (names.size > 4) "${ids.size}개 [$shown …]" else "${ids.size}개 [$shown]"
    }

    /** 지정한 영역의 그림을 전체 기프트 아이콘과 대조합니다. */
    private fun matchIconInRect(
        frame: Bitmap,
        rect: Rect,
        currentPackId: String? = null,
        currentFloor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        if (rect.width() < 8 || rect.height() < 8) return null
        val bmp = runCatching {
            Bitmap.createBitmap(frame, rect.left, rect.top, rect.width(), rect.height())
        }.getOrNull() ?: return null
        return try {
            repository.matchGiftByIcon(bmp, currentPackId, currentFloor, difficulty)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 전투 결과 화면 글자. '전투 승리' 를 '전루 승리' 처럼 한 글자 틀리게 읽곤 해서
     * (인식 성적표: 폴드 승리 화면) '전?승리', '전?패배' 꼴이면 인정한다.
     */
    private fun isRunClearText(text: String): Boolean {
        val flat = text.replace(" ", "")
        return RUN_CLEAR_REGEX.containsMatchIn(flat) ||
            flat.contains("우수사원") || flat.contains("대미지기여")
    }

    private val RUN_CLEAR_REGEX = Regex("전.(승리|패배)")

    // ---------------------------------------------------------------- 획득 팝업 픽셀 검사

    private class PopupPixels(val plateFrac: Float, val plateHue: Int, val titleBrown: Float)

    /**
     * 이름판에서 가장 많은 한 색이 차지하는 비율과 그 색상, 제목 띠의 갈색 비율.
     * 색상은 0~255(0 빨강, 36 노랑, 60 연두, 132 하늘, 156 파랑, 196 보라).
     * 3픽셀마다 하나씩 본다. 2340x1080 에서 이름판 384x173 → 7천 픽셀.
     */
    private fun acquirePopupPixels(frame: Bitmap, rois: ScreenLayoutCalculator.OcrRois): PopupPixels {
        val step = 3
        // 이름판: 채도·밝기가 충분한 픽셀의 색상 분포
        val hist = IntArray(32)
        val plate = rois.acquireNamePlate
        val pw = plate.width()
        val ph = plate.height()
        if (pw < step || ph < step) return PopupPixels(0f, 0, 0f)
        val row = IntArray(pw)
        val hues = IntArray(((pw + step - 1) / step) * ((ph + step - 1) / step))
        var n = 0
        var total = 0
        var y = plate.top
        while (y < plate.bottom) {
            frame.getPixels(row, 0, pw, plate.left, y, pw, 1)
            var x = 0
            while (x < pw) {
                val c = row[x]
                total++
                val hue = saturatedHue(c)
                if (hue >= 0) {
                    hist[hue / 8]++
                    hues[n++] = hue
                }
                x += step
            }
            y += step
        }
        var best = 0
        for (i in 1 until 32) if (hist[i] > hist[best]) best = i
        val center = best * 8 + 4
        var near = 0
        for (i in 0 until n) {
            val d = Math.floorMod(hues[i] - center + 128, 256) - 128
            if (d in -12..12) near++
        }
        val plateFrac = if (total == 0) 0f else near.toFloat() / total

        // 제목 띠: 붉은 기가 도는 중간 밝기 갈색 픽셀 비율
        val title = rois.acquireTitle
        val tw = title.width()
        var brown = 0
        var tTotal = 0
        if (tw >= step) {
            val trow = IntArray(tw)
            var ty = title.top
            while (ty < title.bottom) {
                frame.getPixels(trow, 0, tw, title.left, ty, tw, 1)
                var x = 0
                while (x < tw) {
                    val c = trow[x]
                    val r = Color.red(c)
                    val g = Color.green(c)
                    val b = Color.blue(c)
                    val mx = maxOf(r, g, b)
                    val chroma = mx - minOf(r, g, b)
                    if (r >= g && g >= b && mx in 51..199 && chroma in 16..109) brown++
                    tTotal++
                    x += step
                }
                ty += step
            }
        }
        val titleBrown = if (tTotal == 0) 0f else brown.toFloat() / tTotal
        return PopupPixels(plateFrac, center, titleBrown)
    }

    /**
     * 제목 띠의 글자가 'E.G.O 기프트 정보' 인지. 글자가 차지하는 폭으로 가른다(OCR 없음).
     * 제목 칸 폭 대비 실측: 정보 창 10장 모두 0.50, 획득 팝업 1,170여 장은 글자가 아직 다
     * 안 나온 프레임까지 0.72 이상. 둘 다 가운데 정렬이다.
     */
    private fun isGiftInfoTitle(frame: Bitmap, title: Rect): Boolean {
        val w = title.width()
        // 띠 위아래 테두리를 뺀 글자 줄만
        val top = title.top + (title.height() * 0.37f).toInt()
        val bottom = title.top + (title.height() * 0.81f).toInt()
        if (w < 40 || bottom <= top) return false
        val bright = IntArray(w)
        val row = IntArray(w)
        for (y in top until bottom) {
            frame.getPixels(row, 0, w, title.left, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                if (minOf(Color.red(c), Color.green(c), Color.blue(c)) > 120) bright[x]++
            }
        }
        val first = bright.indexOfFirst { it >= 2 }
        if (first < 0) return false
        val last = bright.indexOfLast { it >= 2 }
        val span = (last - first).toFloat() / w
        val center = (first + last) / 2f / w
        return span in INFO_TITLE_SPAN_MIN..INFO_TITLE_SPAN_MAX && center in 0.48f..0.54f
    }

    /**
     * 이름판 바탕(채도 높은 픽셀) 평균 색에서 가장 약한 성분. 0 빨강, 1 초록, 2 파랑.
     * 색 있는 판이 거의 없으면 -1. 4픽셀마다 하나씩 본다.
     */
    private fun plateWeakestChannel(frame: Bitmap, rect: Rect): Int {
        val left = rect.left.coerceIn(0, frame.width)
        val right = rect.right.coerceIn(left, frame.width)
        val top = rect.top.coerceIn(0, frame.height)
        val bottom = rect.bottom.coerceIn(top, frame.height)
        val w = right - left
        if (w < 4 || bottom - top < 4) return -1
        val row = IntArray(w)
        val sum = LongArray(3)
        var n = 0
        var total = 0
        var y = top
        while (y < bottom) {
            frame.getPixels(row, 0, w, left, y, w, 1)
            var x = 0
            while (x < w) {
                val c = row[x]
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                val mx = maxOf(r, g, b)
                if (mx > 120 && mx - minOf(r, g, b) > 120) {
                    sum[0] += r.toLong(); sum[1] += g.toLong(); sum[2] += b.toLong(); n++
                }
                total++
                x += 4
            }
            y += 4
        }
        if (n * 5 < total) return -1
        return (0..2).minByOrNull { sum[it] } ?: -1
    }

    /** 이름판 테두리를 뺀 안쪽. 좌우 6%, 위아래 16% 를 깎는다. */
    private fun innerPlate(rect: Rect): Rect {
        val dx = rect.width() * 6 / 100
        val dy = rect.height() * 16 / 100
        return Rect(rect.left + dx, rect.top + dy, rect.right - dx, rect.bottom - dy)
    }

    /** 채도(>115/255)와 밝기(>90/255)가 충분하면 색상(0~255), 아니면 -1 */
    private fun saturatedHue(c: Int): Int {
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        if (mx <= 90) return -1
        val chroma = mx - mn
        if (chroma * 255 <= 115 * mx) return -1
        val h = when (mx) {
            r -> 60f * (((g - b).toFloat() / chroma) % 6f)
            g -> 60f * ((b - r).toFloat() / chroma + 2f)
            else -> 60f * ((r - g).toFloat() / chroma + 4f)
        }
        val deg = if (h < 0) h + 360f else h
        return (deg * 255f / 360f).toInt().coerceIn(0, 255)
    }

    /** 읽은 글자에서 기호·공백을 빼면 기프트 이름(또는 별칭)과 그대로 같은지 */
    private fun isExactName(text: String, gift: GiftData): Boolean {
        val read = NameMatcher.normalize(text.replace("\n", ""))
        if (read.length < 2) return false
        if ((listOf(gift.name) + gift.aliases).any { NameMatcher.normalize(it) == read }) return true
        if (NameMatcher.readsHanjaName(gift, read)) return true
        // ㄹ/ㅌ 처럼 이 글꼴에서 늘 헷갈리는 글자만 다르면 똑같이 읽은 것으로 본다.
        // 그렇게 모은 글자가 다른 기프트와 겹치면 인정하지 않는다.
        val key = NameMatcher.confusableKey(text)
        return key.length >= 3 && key == NameMatcher.confusableKey(gift.name) &&
            (confusableCounts()[key] ?: 0) == 1
    }

    private var confusableCache: Pair<Int, Map<String, Int>>? = null

    private fun confusableCounts(): Map<String, Int> {
        val all = repository.allGiftsForNameMatch()
        confusableCache?.let { (size, map) -> if (size == all.size) return map }
        val map = all.groupingBy { NameMatcher.confusableKey(it.name) }.eachCount()
        confusableCache = all.size to map
        return map
    }

    private suspend fun recognizeRect(
        source: Bitmap,
        rect: Rect,
        boostContrast: Boolean = false,
        customPaint: Paint? = null
    ): String {
        batchedText[OcrKey(rect, boostContrast, customPaint)]?.let { return it }
        val prepared = prepareRoiForOcr(source, rect, boostContrast, customPaint) ?: return ""
        ocrCalls++
        val ocrStart = System.nanoTime()
        try {
            return recognizePrepared(prepared, rect)
        } finally {
            ocrNanos += System.nanoTime() - ocrStart
        }
    }

    private suspend fun recognizePrepared(prepared: PreparedRoi, rect: Rect): String {
        val image = InputImage.fromBitmap(prepared.bitmap, 0)
        return suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnCompleteListener { task ->
                    val text = if (task.isSuccessful) task.result?.text.orEmpty() else ""
                    ocrInputHook?.let { hook -> runCatching { hook(rect, prepared.bitmap, text) } }
                    // ML Kit 가 비트맵을 다 쓴 뒤에만 해제한다. 코루틴이 취소된 경우도 여기서 정리된다.
                    prepared.bitmap.recycle()
                    trace(rect, text, if (task.isSuccessful) confidenceOf(task.result) else "")
                    if (cont.isActive) {
                        cont.resume(text)
                    }
                }
        }
    }

    private val plainPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 카드가 있어야 하는데 이름을 못 맞춘 칸의 가운데 x(px). */
    private fun missingPackColumns(
        frame: Bitmap,
        blocks: List<Pair<String, Rect>>,
        takenCenters: Set<Float>,
        halfPhase: Boolean
    ): List<Float> {
        val pitch = ScreenLayoutCalculator.packColumnPitchPx(frame.width, frame.height)
        val seen = blocks.filter { it.first.trim().length >= 2 }.map { it.second.exactCenterX() } +
            takenCenters.map { it * frame.width }
        return ScreenLayoutCalculator.packCardCentersPx(seen, frame.width, frame.height, halfPhase)
            .filter { px -> takenCenters.none { kotlin.math.abs(it * frame.width - px) < pitch * 0.3f } }
    }

    /** 띠 전체를 가장 약한 성분 흑백으로 읽는다. 상자는 원본 좌표. */
    private suspend fun recognizeWeakestChannelStrip(frame: Bitmap, rect: Rect): List<Pair<String, Rect>> {
        val bmp = weakestChannelBitmap(frame, rect) ?: return emptyList()
        try {
            return recognizeTextBlocks(bmp, Rect(0, 0, bmp.width, bmp.height), customPaint = plainPaint).map { (t, r) ->
                t to Rect(r.left + rect.left, r.top + rect.top, r.right + rect.left, r.bottom + rect.top)
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun weakestChannelBitmap(source: Bitmap, rect: Rect): Bitmap? {
        val left = rect.left.coerceIn(0, source.width)
        val top = rect.top.coerceIn(0, source.height)
        val w = (rect.right.coerceIn(left, source.width) - left)
        val h = (rect.bottom.coerceIn(top, source.height) - top)
        if (w < 8 || h < 8) return null
        val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val row = IntArray(w)
        for (y in 0 until h) {
            source.getPixels(row, 0, w, left, top + y, w, 1)
            for (i in 0 until w) {
                val px = row[i]
                val m = minOf((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
                row[i] = (0xFF shl 24) or (m shl 16) or (m shl 8) or m
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bmp
    }

    private suspend fun recognizeTextBlocks(
        source: Bitmap,
        rect: Rect,
        boostContrast: Boolean = false,
        customPaint: Paint? = null
    ): List<Pair<String, Rect>> {
        val prepared = prepareRoiForOcr(source, rect, boostContrast, customPaint) ?: return emptyList()
        val scale = prepared.scale
        val image = InputImage.fromBitmap(prepared.bitmap, 0)
        return suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnCompleteListener { task ->
                    val result = if (task.isSuccessful) task.result else null
                    ocrInputHook?.let { hook ->
                        runCatching { hook(rect, prepared.bitmap, result?.text.orEmpty()) }
                    }
                    prepared.bitmap.recycle()
                    if (!cont.isActive) return@addOnCompleteListener
                    if (!task.isSuccessful || result == null) {
                        cont.resume(emptyList())
                        return@addOnCompleteListener
                    }
                    run {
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
                        ocrTrace?.add("blocks ${rect.top}: " + out.joinToString(" | ") {
                            "${it.second.centerX()}:'${it.first.replace("\n", "/")}'"
                        })
                        cont.resume(out)
                    }
                }
        }
    }

    private data class PreparedRoi(val bitmap: Bitmap, val scale: Float)

    /** 한 프레임 안에서 같은 칸을 같은 필터로 읽는 요청. Paint 는 같은 객체인지로 비교한다. */
    private class OcrKey(val rect: Rect, val boost: Boolean, val paint: Paint?) {
        override fun equals(other: Any?) = other is OcrKey &&
            other.rect == rect && other.boost == boost && other.paint === paint
        override fun hashCode() = (rect.hashCode() * 31 + boost.hashCode()) * 31 + System.identityHashCode(paint)
    }

    /**
     * 전투 중 멈춤. OCR 로 전투 화면을 확인한 순간 왼쪽 위 WAVE·TURN 상자와 오른쪽 위
     * '« MAX' 버튼 자리를 작은 흑백 그림으로 떠 둔다. 다음 프레임부터 두 자리가 그대로면 전투가
     * 이어지는 것으로 보고 OCR 을 하나도 안 돌린다(12/23 진단: 전투 2,790장에 584초).
     * 전투가 끝나 보상·승리 화면으로 바뀌거나 연출로 화면 장식이 사라지면 자리가 달라지니
     * 바로 예전처럼 끝까지 본다. 혹시 몰라 [COMBAT_HOLD_MAX_MS] 마다 한 번은 OCR 로 다시 확인한다.
     * 자리가 어긋나는 기기(다른 화면비)에서는 그냥 맞지 않아 멈추지 않을 뿐 틀리지는 않는다.
     */
    private class CombatHold(val left: IntArray, val right: IntArray, val atMs: Long)

    private var combatHold: CombatHold? = null

    private fun hudRects(frame: Bitmap): Pair<Rect, Rect> {
        val w = frame.width
        val h = frame.height
        return Rect((w * 0.045f).toInt(), (h * 0.035f).toInt(), (w * 0.13f).toInt(), (h * 0.16f).toInt()) to
            Rect((w * 0.815f).toInt(), (h * 0.035f).toInt(), (w * 0.90f).toInt(), (h * 0.10f).toInt())
    }

    /** [rect] 를 32×8 흑백으로 줄인 값 */
    private fun hudThumb(frame: Bitmap, rect: Rect): IntArray {
        val out = IntArray(HUD_THUMB_W * HUD_THUMB_H)
        val rw = rect.width().coerceAtLeast(1)
        val rh = rect.height().coerceAtLeast(1)
        for (ty in 0 until HUD_THUMB_H) for (tx in 0 until HUD_THUMB_W) {
            val x = (rect.left + (tx + 0.5f) * rw / HUD_THUMB_W).toInt().coerceIn(0, frame.width - 1)
            val y = (rect.top + (ty + 0.5f) * rh / HUD_THUMB_H).toInt().coerceIn(0, frame.height - 1)
            val px = frame.getPixel(x, y)
            out[ty * HUD_THUMB_W + tx] = (((px shr 16) and 0xFF) * 3 + ((px shr 8) and 0xFF) * 6 + (px and 0xFF)) / 10
        }
        return out
    }

    private fun meanDiff(a: IntArray, b: IntArray): Int {
        var sum = 0
        for (i in a.indices) sum += kotlin.math.abs(a[i] - b[i])
        return sum / a.size
    }

    private fun combatHoldMatches(frame: Bitmap): Boolean {
        val hold = combatHold ?: return false
        if (android.os.SystemClock.elapsedRealtime() - hold.atMs > COMBAT_HOLD_MAX_MS) return false
        val (l, r) = hudRects(frame)
        return meanDiff(hudThumb(frame, l), hold.left) <= HUD_MATCH_MAX_DIFF &&
            meanDiff(hudThumb(frame, r), hold.right) <= HUD_MATCH_MAX_DIFF
    }

    private fun updateCombatHold(frame: Bitmap, r: DetectionResult) {
        when {
            r.debugSummary == COMBAT_HOLD_SUMMARY -> Unit
            r.screen == ScreenKind.COMBAT -> {
                val (l, rt) = hudRects(frame)
                combatHold = CombatHold(hudThumb(frame, l), hudThumb(frame, rt), android.os.SystemClock.elapsedRealtime())
            }
            // 연출로 장식이 잠깐 사라진 프레임(UNKNOWN)에는 떠 둔 그림을 버리지 않는다.
            r.screen == ScreenKind.UNKNOWN -> Unit
            else -> combatHold = null
        }
    }

    /** 이번 프레임에서 한꺼번에 읽어 둔 칸의 글자. 프레임마다 비운다. */
    private val batchedText = HashMap<OcrKey, String>()

    /**
     * 여러 칸을 각자 필터로 손본 뒤 세로로 이어 붙여 OCR 을 한 번만 돌리고, 줄마다 어느 칸에서
     * 나왔는지 세로 위치로 나눠 [batchedText] 에 넣는다. 칸 사이는 검은 띠로 넉넉히 띄워
     * 다른 칸 글자가 한 덩어리로 묶이지 않게 한다. 실패하면 아무것도 넣지 않아 예전처럼
     * 칸마다 따로 읽게 된다.
     */
    private suspend fun prefetchBatch(frame: Bitmap, keys: List<OcrKey>) {
        val parts = keys.mapNotNull { k ->
            prepareRoiForOcr(frame, k.rect, k.boost, k.paint)?.let { k to it }
        }
        if (parts.isEmpty()) return
        val gap = BATCH_GAP_PX
        val width = parts.maxOf { it.second.bitmap.width }
        val height = parts.sumOf { it.second.bitmap.height } + gap * (parts.size + 1)
        val sheet = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
        if (sheet == null) {
            parts.forEach { it.second.bitmap.recycle() }
            return
        }
        val bands = ArrayList<Pair<OcrKey, IntRange>>(parts.size)
        Canvas(sheet).apply {
            drawColor(Color.BLACK)
            var y = gap
            for ((k, prep) in parts) {
                drawBitmap(prep.bitmap, 0f, y.toFloat(), null)
                bands += k to (y until y + prep.bitmap.height)
                y += prep.bitmap.height + gap
                prep.bitmap.recycle()
            }
        }
        ocrCalls++
        val ocrStart = System.nanoTime()
        val lines: List<Pair<String, Rect>> = try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(InputImage.fromBitmap(sheet, 0))
                    .addOnCompleteListener { task ->
                        val out = if (task.isSuccessful) {
                            task.result?.textBlocks.orEmpty().flatMap { b ->
                                b.lines.mapNotNull { l -> l.boundingBox?.let { l.text to it } }
                            }
                        } else emptyList()
                        sheet.recycle()
                        if (cont.isActive) cont.resume(out)
                    }
            }
        } finally {
            ocrNanos += System.nanoTime() - ocrStart
        }
        val texts = HashMap<OcrKey, MutableList<String>>()
        for ((text, box) in lines) {
            val cy = box.centerY()
            val band = bands.firstOrNull { cy in it.second } ?: continue
            texts.getOrPut(band.first) { mutableListOf() }.add(text)
        }
        for ((k, _) in bands) {
            val t = texts[k]?.joinToString("\n").orEmpty()
            batchedText[k] = t
            trace(k.rect, t, " (묶음)")
        }
    }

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
        val paint = customPaint
            ?: (if (boostContrast) buildAutoLevelPaint(source, left, top, right, bottom) else null)
            ?: if (boostContrast) enhanceGrayscalePaint else grayscalePaint
        canvas.drawBitmap(source, Rect(left, top, right, bottom), Rect(0, 0, outW, outH), paint)
        return PreparedRoi(out, scale)
    }

    /**
     * ROI 전체가 어두우면(흐려진 SKIP 버튼처럼 어두운 판 위 회색 글씨) 128 기준 고정 대비 필터는
     * 전부 검정으로 눌러 버려 글자가 사라진다. 그런 ROI 는 실제 밝기 분포를 0..255 로 펴 준다.
     * 이미 충분히 밝거나 명암 차가 거의 없으면 null 을 돌려 기본 필터를 쓰게 한다.
     */
    private fun buildAutoLevelPaint(source: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Paint? {
        val w = right - left
        val h = bottom - top
        if (w < 8 || h < 8) return null
        if (lumaRowBuf.size < w) lumaRowBuf = IntArray(w)

        val hist = IntArray(AUTO_LEVEL_BINS)
        var samples = 0
        val rowStep = (h / AUTO_LEVEL_ROWS).coerceAtLeast(1)
        val colStep = (w / AUTO_LEVEL_COLS).coerceAtLeast(1)
        var y = top
        while (y < bottom) {
            source.getPixels(lumaRowBuf, 0, w, left, y, w, 1)
            var i = 0
            while (i < w) {
                val px = lumaRowBuf[i]
                val luma = (((px shr 16) and 0xFF) * 77 +
                    ((px shr 8) and 0xFF) * 151 +
                    (px and 0xFF) * 28) shr 8
                hist[(luma * AUTO_LEVEL_BINS) shr 8]++
                samples++
                i += colStep
            }
            y += rowStep
        }
        if (samples < 32) return null

        // 양 끝 2% 를 잘라내 단일 픽셀 노이즈에 휘둘리지 않게 한다
        val cut = samples * 2 / 100
        var acc = 0
        var loBin = 0
        while (loBin < AUTO_LEVEL_BINS - 1 && acc + hist[loBin] <= cut) {
            acc += hist[loBin]
            loBin++
        }
        acc = 0
        var hiBin = AUTO_LEVEL_BINS - 1
        while (hiBin > 0 && acc + hist[hiBin] <= cut) {
            acc += hist[hiBin]
            hiBin--
        }

        val binSize = 256 / AUTO_LEVEL_BINS
        val lo = loBin * binSize
        val hi = (hiBin + 1) * binSize - 1
        if (hi >= DARK_ROI_MAX_LUMA || hi - lo < MIN_AUTO_LEVEL_SPAN) return null

        val scale = 255f / (hi - lo)
        val offset = -lo * scale
        autoLevelMatrix.set(
            floatArrayOf(
                0.299f * scale, 0.587f * scale, 0.114f * scale, 0f, offset,
                0.299f * scale, 0.587f * scale, 0.114f * scale, 0f, offset,
                0.299f * scale, 0.587f * scale, 0.114f * scale, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
        autoLevelPaint.colorFilter = ColorMatrixColorFilter(autoLevelMatrix)
        return autoLevelPaint
    }

    /**
     * 이벤트 화면. 결과로 기프트를 주는 경우가 있어 보상 카드를 함께 본다.
     *
     * 모든 이벤트 프레임에서 OCR 을 더 돌리지 않도록, 보상 카드의 빨간 이름판을
     * 픽셀로 먼저 검사한다. 실측 붉은 비율은 보상 화면 0.458, 선택지·팝업·맵·
     * 보유 목록은 모두 0.003 이하라 넉넉히 갈린다.
     */
    private suspend fun eventSceneResult(
        frame: Bitmap,
        rois: ScreenLayoutCalculator.OcrRois,
        currentPackId: String?,
        currentFloor: Int?,
        difficulty: Difficulty,
        frameMoving: Boolean
    ): DetectionResult {
        if (!hasRewardPlate(frame, rois.eventRewardPlate)) {
            return DetectionResult(screen = ScreenKind.EVENT_SCENE, debugSummary = "이벤트/연출 화면")
        }
        val cardText = recognizeRect(frame, rois.eventRewardCard, boostContrast = true)
        if (!cardText.contains("득")) {   // '획득' 이 '확득'·'득' 으로 읽히기도 한다
            return DetectionResult(screen = ScreenKind.EVENT_SCENE, debugSummary = "이벤트/연출 화면")
        }
        repository.matchGiftFromOcr(cardText, currentPackId, currentFloor, difficulty)?.let { gift ->
            return DetectionResult(
                screen = ScreenKind.EVENT_SCENE,
                newlyAcquiredGiftIds = setOf(gift.id),
                debugSummary = "이벤트 보상 획득: ${gift.name}"
            )
        }
        // 테마팩 고유가 아닌 기프트. 카드에는 설명 문단까지 있어 통째로는 못 맞추므로
        // 'E.G.O 기프트 <이름> 획득!' 줄에서 이름만 떼고, 이름판 줄도 한 줄씩 본다.
        val candidates = buildList {
            EVENT_GIFT_NAME.find(cardText.replace("\n", " "))?.groupValues?.get(1)?.let { add(it) }
            addAll(cardText.lines())
        }
        for (t in candidates) {
            val any = repository.matchAnyGiftByName(t) ?: continue
            return DetectionResult(
                screen = ScreenKind.EVENT_SCENE,
                newlyAcquiredGiftIds = setOf(any.first.id),
                debugSummary = "이벤트 보상 획득: ${any.first.name} (전체)"
            )
        }
        return DetectionResult(screen = ScreenKind.EVENT_SCENE, debugSummary = "이벤트 보상: 이름 인식 실패 '${cardText.replace("\n", "/").take(80)}'")
    }

    // 예전에는 보상 카드가 없는 이벤트 화면에서 왼쪽 이야기 글의 'E.G.O 기프트 ○○ 획득!'
    // 문장으로도 기프트를 받았다(048, 124, 126). 선택 전에 보상을 미리 알리는 글이나 같은
    // 그림을 똑같이 잘못 읽는 경우를 막을 길이 없어 사용자 결정으로 뺐다(12/21). 이벤트
    // 보상 카드와 획득 팝업, 보유 목록이 남는다.

    /**
     * 보상 카드의 이름판이 있는지 픽셀로만 본다.
     *
     * 예전에는 빨간 판만 봤다. 그런데 이름판 색은 기프트마다 다르다(획득 팝업 사진:
     * 하늘·연두·주황·노랑·보라·빨강). 빨강이 아니면 이벤트 보상을 아예 안 읽었다.
     * 이제 한 색이 차지하는 비율을 본다. 실측: 보상 화면 0.45, 다른 화면 최대 0.37.
     * 이벤트 화면으로 판정된 뒤에만 부르므로 이 값만으로 거르지 않고 OCR 로 '획득' 을 확인한다.
     */
    private fun hasRewardPlate(frame: Bitmap, rect: Rect): Boolean =
        hasRedRewardPlate(frame, rect) || dominantHueFraction(frame, rect) >= EVENT_PLATE_MIN

    /** 한 색(색상 ±12/255)이 차지하는 비율. 채도·밝기가 낮은 픽셀은 분모에만 든다. */
    private fun dominantHueFraction(frame: Bitmap, rect: Rect): Float {
        val step = 3
        val w = rect.width()
        if (w < step || rect.height() < step) return 0f
        val row = IntArray(w)
        val hist = IntArray(32)
        val hues = ArrayList<Int>()
        var total = 0
        var y = rect.top
        while (y < rect.bottom) {
            frame.getPixels(row, 0, w, rect.left, y, w, 1)
            var x = 0
            while (x < w) {
                total++
                val hue = saturatedHue(row[x])
                if (hue >= 0) {
                    hist[hue / 8]++
                    hues.add(hue)
                }
                x += step
            }
            y += step
        }
        if (total == 0) return 0f
        var best = 0
        for (i in 1 until 32) if (hist[i] > hist[best]) best = i
        val center = best * 8 + 4
        val near = hues.count { (Math.floorMod(it - center + 128, 256) - 128) in -12..12 }
        return near.toFloat() / total
    }

    private fun hasRedRewardPlate(frame: Bitmap, rect: Rect): Boolean {
        val w = rect.width()
        val h = rect.height()
        if (w <= 0 || h <= 0) return false
        var red = 0
        var seen = 0
        val stepX = (w / 24).coerceAtLeast(1)
        val stepY = (h / 10).coerceAtLeast(1)
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            while (x < rect.right) {
                val px = frame.getPixel(x, y)
                val r = Color.red(px)
                if (r > 95 && r - Color.green(px) > 45 && r - Color.blue(px) > 45) red++
                seen++
                x += stepX
            }
            y += stepY
        }
        return seen > 0 && red.toFloat() / seen >= 0.15f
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

    /**
     * 탐사 맵 하단의 덱 인격 바를 잘라 돌려준다.
     * ROI 계산을 한곳에 두려고 분석기에 둔다. OCR 은 돌리지 않는다.
     */
    fun cropPartyBar(frame: Bitmap, safeLeft: Int, safeRight: Int): Bitmap? {
        val rois = ScreenLayoutCalculator.computeOcrRois(frame.width, frame.height, safeLeft, safeRight)
        val r = rois.partyBar
        if (r.width() < 16 || r.height() < 8) return null
        return runCatching {
            Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height())
        }.getOrNull()
    }

    fun close() {
        recognizer.close()
    }

    private companion object {
        /** 획득 팝업 픽셀 판정(인식 성적표 124장 실측, acquirePopupPixels 참고) */
        const val POPUP_PLATE_MIN = 0.50f

        const val COMBAT_HOLD_SUMMARY = "전투 중 (OCR 쉼)"
        const val COMBAT_HOLD_MAX_MS = 5_000L
        const val HUD_THUMB_W = 32
        const val HUD_THUMB_H = 8
        /** 0~255 흑백 평균 차이. TURN 숫자가 바뀌는 정도는 넘지 않는다. */
        const val HUD_MATCH_MAX_DIFF = 14

        /** 묶어 읽을 때 칸 사이 검은 띠 높이 */
        const val BATCH_GAP_PX = 48
        const val POPUP_PLATE_PARTIAL_MIN = 0.15f
        const val POPUP_TITLE_BROWN_MIN = 0.45f
        /** 'E.G.O 기프트 정보' 제목이 제목 칸에서 차지하는 폭(isGiftInfoTitle) */
        const val INFO_TITLE_SPAN_MIN = 0.44f
        const val INFO_TITLE_SPAN_MAX = 0.58f
        /** 이벤트 보상 카드 이름판(아무 색)의 한 색 비율 하한 */
        const val EVENT_PLATE_MIN = 0.30f
        /** 'E.G.O 기프트 <이름> 획득!' 에서 이름. '기프드' 처럼 끝 글자가 틀리게 읽히곤 한다. */
        // '획득' 이 '확득', '득' 으로 읽히기도 한다(048, 126). 기프트 이름에 '득' 은 없다.
        val EVENT_GIFT_NAME = Regex("기프[트드르]\\s*(.+?)\\s*[획확휙홱]?득")
        /** 이 색상 범위(노랑 36 ~ 연두 60)의 이름판은 파랑 성분부터 읽는다 */
        const val BRIGHT_PLATE_HUE_MIN = 28
        const val BRIGHT_PLATE_HUE_MAX = 80

        /** 오토레벨 히스토그램 해상도와 표본 격자 */
        const val AUTO_LEVEL_BINS = 32
        const val AUTO_LEVEL_ROWS = 24
        const val AUTO_LEVEL_COLS = 48

        /** 이 밝기보다 밝은 픽셀이 있으면 평범한 ROI 로 보고 기본 필터를 쓴다 */
        const val DARK_ROI_MAX_LUMA = 110

        /** 명암 차가 이보다 작으면 늘려 봐야 노이즈만 커진다 */
        const val MIN_AUTO_LEVEL_SPAN = 10
    }
}
