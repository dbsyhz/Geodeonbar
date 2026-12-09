package com.limbus.giftoverlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.databinding.ActivityRouteWizardBinding
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.FloorPlan
import com.limbus.giftoverlay.model.ObservationGift
import com.limbus.giftoverlay.model.PackData
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.model.Sinners
import com.limbus.giftoverlay.records.ChamferFillDrawable
import com.limbus.giftoverlay.records.IdentityFrameDrawable
import com.limbus.giftoverlay.util.LimbusButtonEffects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RouteWizardActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SLOT_INDEX = "slot_index"
        const val EXTRA_ROUTE_NAME = "route_name"
        const val EXTRA_DIFFICULTY = "difficulty"
        private const val MIN_GRID_COLUMNS = 4
        private const val TARGET_CARD_WIDTH_DP = 64
        private const val PACK_CARD_ASPECT_RATIO = 1.32f
        private const val STEP_OBSERVE = -1      // 판 시작 관측 기프트 (최대 3개)
        private const val STEP_SKILLS = 0        // 수감자별 1·2·3스킬 목표 갯수
        private const val STEP_MID_POOL = 5      // 5~10층 (최대 6개, 챕터 구분 O)
        private const val STEP_EXTREME_POOL = 6  // 11~15층 (최대 5개, 챕터 구분 X)
        private const val MAX_MID_PACKS = 6
        private const val MAX_EXTREME_PACKS = 5

        private val CHAPTER_ORDER = listOf(
            "1장 관련 팩",
            "2장 관련 팩",
            "3장 관련 팩",
            "3.5장 관련 팩",
            "4장 관련 팩",
            "4.5장 관련 팩",
            "5장 관련 팩",
            "5.5장 관련 팩",
            "6장 관련 팩",
            "6.5장 관련 팩",
            "7장 관련 팩",
            "7.5장 관련 팩",
            "8장 관련 팩",
            "8.5장 관련 팩",
            "9장 관련 팩",
            "9.5장 관련 팩",
            "10장 관련 팩",
            "발푸르기스의 밤",
            "거울굴절철도",
            "기타"
        )

        private val PACK_CHAPTER_MAP: Map<String, String> = mapOf(
            // 1장
            "속하지 못하는" to "1장 관련 팩",
            "잊혀진 자들" to "1장 관련 팩",
            // 2장
            "공장 자동화" to "2장 관련 팩",
            "사랑할 수 없는" to "2장 관련 팩",
            "카지노 푸어" to "2장 관련 팩",
            // 3장
            "신앙과 침식" to "3장 관련 팩",
            "마주하지 않는" to "3장 관련 팩",
            "못과 망치" to "3장 관련 팩",
            // 3.5장
            "헬스치킨" to "3.5장 관련 팩",
            // 4장
            "낙화" to "4장 관련 팩",
            "변하지 않는" to "4장 관련 팩",
            "둥지, 공방, 기술" to "4장 관련 팩",
            "흘리는 것들" to "4장 관련 팩",
            "개화하는 녹림" to "4장 관련 팩",
            // 4.5장
            "우.미.다" to "4.5장 관련 팩",
            "우.미.다 게.판" to "4.5장 관련 팩",
            // 5장
            "기어오는 심연" to "5장 관련 팩",
            "악으로 규정되는" to "5장 관련 팩",
            "레이크 월드" to "5장 관련 팩",
            "핏물진 비린내" to "5장 관련 팩",
            // 5.5장
            "20번구의 기적" to "5.5장 관련 팩",
            "20번구의 기적 BokGak" to "5.5장 관련 팩",
            "육참골단" to "5.5장 관련 팩",
            "육참골단 BokGak" to "5.5장 관련 팩",
            // 6장
            "저택의 부산물" to "6장 관련 팩",
            "어느 세계" to "6장 관련 팩",
            "마음이 어긋나는" to "6장 관련 팩",
            // 6.5장
            "시간살인시간" to "6.5장 관련 팩",
            "시간살인시간 BokGak" to "6.5장 관련 팩",
            "워프특급 살인사건" to "6.5장 관련 팩",
            "워프특급 살인사건 BokGak" to "6.5장 관련 팩",
            // 7장
            "다시 열린 라만차랜드" to "7장 관련 팩",
            "끝나지 않는 행렬" to "7장 관련 팩",
            "꿈이 끝나는" to "7장 관련 팩",
            "축복의 카니발" to "7장 관련 팩",
            "라만차랜드의 주인" to "7장 관련 팩",
            "혈귀가 되지 못한 자들" to "7장 관련 팩",
            // 7.5장
            "LCB 정기검진" to "7.5장 관련 팩",
            "LCB 정기검진 BokGak" to "7.5장 관련 팩",
            "심야청소" to "7.5장 관련 팩",
            "심야청소 BokGak" to "7.5장 관련 팩",
            // 8장
            "사대 가문과 욕망" to "8장 관련 팩",
            "바라볼 수밖에 없는" to "8장 관련 팩",
            "현혹, 방황, 불신" to "8장 관련 팩",
            "삽시호" to "8장 관련 팩",
            "N사 신 구인회" to "8장 관련 팩",
            // 8.5장
            "절차탁춘" to "8.5장 관련 팩",
            // 9장
            "교본" to "9장 관련 팩",
            "검과 작품" to "9장 관련 팩",
            "끊어지지 않는" to "9장 관련 팩",
            // 10장
            "오픈런" to "10장 관련 팩",
            "번잡한 색채" to "10장 관련 팩",
            "보존의 신념" to "10장 관련 팩",
            "탐식의 재림" to "10장 관련 팩",
            // 9.5장
            "타래 엮기" to "9.5장 관련 팩",
            "경험기억" to "9.5장 관련 팩",
            // 발푸르기스의 밤
            "자색 정오의 시련" to "발푸르기스의 밤",
            "탄환이 찍은 마침표" to "발푸르기스의 밤",
            "증오와 절망" to "발푸르기스의 밤",
            "호박색 어스름의 시련" to "발푸르기스의 밤",
            "새벽 뒤 꿰뚫어 오는 쐐기" to "발푸르기스의 밤",
            "녹빛 여명의 시련" to "발푸르기스의 밤",
            "어느 도서관의 어떤 책 속으로" to "발푸르기스의 밤",
            "코드 퍼플" to "발푸르기스의 밤",
            // 거울굴절철도
            "1호선" to "거울굴절철도",
            "1호선 : 광기" to "거울굴절철도",
            "2호선" to "거울굴절철도",
            "영겁의 굴레" to "거울굴절철도",
            "3호선" to "거울굴절철도",
            "3호선 - 종착역" to "거울굴절철도",
            "4호선 - 제 3 구간" to "거울굴절철도",
            "4호선 - 제 4 구간" to "거울굴절철도",
            "5호선" to "거울굴절철도"
        )
    }

    private data class PackCardRefs(
        val packId: String,
        val cardView: LinearLayout,
        val labelView: TextView,
        val selectOverlay: View,
        val badgeView: TextView
    )

    private class PortraitCardFrame(
        context: Context,
        private val heightRatio: Float,
        private val widthScale: Float = 1.0f
    ) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availW = MeasureSpec.getSize(widthMeasureSpec)
            val scaledW = (availW * widthScale).toInt().coerceAtLeast(1)
            val scaledH = (scaledW * heightRatio).toInt().coerceAtLeast(1)
            val exactW = MeasureSpec.makeMeasureSpec(scaledW, MeasureSpec.EXACTLY)
            val exactH = MeasureSpec.makeMeasureSpec(scaledH, MeasureSpec.EXACTLY)
            super.onMeasure(exactW, exactH)
        }
    }

    private lateinit var binding: ActivityRouteWizardBinding
    private lateinit var packRepository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var slotIndex: Int = 0
    private var routeName: String = ""
    private var maxFloor: Int = 15
    /** 노말은 5층에서 끝나고 층마다 하나씩 고른다. 하드는 5~10층과 11~15층을 묶어 고른다. */
    private var difficulty: Difficulty = Difficulty.HARD
    private var currentStep: Int = STEP_OBSERVE // -1 = 관측, 0 = 스킬 갯수, 1..4 = 개별 층, 5 = 5~10층(6개), 6 = 11~15층(5개)
    private var renderGeneration: Int = 0

    // 1~4층 개별 선택
    private val earlyPlans = mutableMapOf<Int, FloorPlan>()
    private var selectedEarlyPackId: String? = null
    private val selectedEarlyGiftIds = linkedSetOf<String>()

    // 5~10층 최대 6개 일괄 선택
    private val midSelections = linkedMapOf<String, MutableSet<String>>()
    private var focusedMidPackId: String? = null

    // 11~15층 최대 5개 일괄 선택
    private val extremeSelections = linkedMapOf<String, MutableSet<String>>()
    private var focusedExtremePackId: String? = null

    private val currentPackCards = mutableListOf<PackCardRefs>()

    // 수감자별 1·2·3스킬 목표 갯수. null 이면 정하지 않은 수감자.
    private val skillTargets = arrayOfNulls<IntArray>(Sinners.COUNT)

    // 관측 기프트. 고른 순서를 지킨다.
    private val observedIds = linkedSetOf<String>()
    private var observeKeyword: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteWizardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        packRepository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        routeRepository = RoutePresetRepository(this)

        slotIndex = intent.getIntExtra(EXTRA_SLOT_INDEX, 0)
        routeName = intent.getStringExtra(EXTRA_ROUTE_NAME).orEmpty().ifBlank { "루트 ${slotIndex + 1}" }
        val existing = routeRepository.getSlot(slotIndex)
        // 난이도는 루트 이름을 지을 때 고른다. 그 값이 없으면 저장된 것을 쓴다.
        val picked = intent.getStringExtra(EXTRA_DIFFICULTY).orEmpty()
            .ifBlank { existing.difficulty }   // 접근자가 null 을 빈 문자열로 바꾼다
        difficulty = if (picked == "normal") Difficulty.NORMAL else Difficulty.HARD
        maxFloor = if (isNormal) 5 else 15
        for (fp in existing.floors.sortedBy { it.floor }) {
            when {
                fp.floor <= earlyLast() -> earlyPlans[fp.floor] = fp
                fp.floor in 5..10 -> if (midSelections.size < MAX_MID_PACKS && fp.packId.isNotBlank() && !midSelections.containsKey(fp.packId)) {
                    midSelections[fp.packId] = fp.giftIds.toMutableSet()
                }
                fp.floor in 11..15 -> if (extremeSelections.size < MAX_EXTREME_PACKS && fp.packId.isNotBlank() && !extremeSelections.containsKey(fp.packId)) {
                    extremeSelections[fp.packId] = fp.giftIds.toMutableSet()
                }
            }
        }

        val known = packRepository.getObservation().gifts.map { it.id }.toSet()
        existing.observedGifts.filter { it in known }
            .take(packRepository.getObservation().maxSelect)
            .forEach { observedIds.add(it) }

        for (i in 0 until Sinners.COUNT) {
            skillTargets[i] = existing.skillCountsOf(i)?.toIntArray()
        }

        binding.tvWizardName.text = routeName
        binding.tvWizardDifficulty.text = if (isNormal) "노말" else "하드"
        setupButtons()
        LimbusButtonEffects.applyToAllButtons(binding.root)
        binding.layoutPackList.post {
            if (!isFinishing && !isDestroyed) {
                loadStep(firstStep())
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private val isNormal get() = difficulty == Difficulty.NORMAL

    /** 층마다 하나씩 고르는 구간의 마지막 층. 노말은 5층까지가 전부다. */
    private fun earlyLast(): Int = if (isNormal) 5 else 4

    private fun lastStep(): Int = if (isNormal) 5 else STEP_EXTREME_POOL

    private fun floorsOf(pack: PackData): List<Int> = when (difficulty) {
        Difficulty.NORMAL -> pack.floorsNormal.ifEmpty { pack.floors }
        else -> pack.floorsHard.ifEmpty { pack.floors }
    }



    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setupButtons() {
        binding.btnWizardCancel.setOnClickListener {
            finish()
        }

        binding.btnWizardPrev.setOnClickListener {
            if (currentStep > firstStep()) {
                saveCurrentStep()
                loadStep(currentStep - 1)
            }
        }

        binding.btnWizardNext.setOnClickListener {
            if (currentStep == STEP_SKILLS) {
                val bad = (0 until Sinners.COUNT).filter { i ->
                    skillTargets[i]?.let { it.sum() != Sinners.SKILL_TOTAL } == true
                }
                if (bad.isNotEmpty()) {
                    Toast.makeText(this, "합 6 아님: " + bad.joinToString(", ") { Sinners.NAMES[it] }, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }
            saveCurrentStep()
            if (currentStep < lastStep()) {
                loadStep(currentStep + 1)
            } else {
                saveFinalPresetAndFinish()
            }
        }
    }

    /** 관측 목록을 못 불러왔으면 관측 단계를 건너뛴다. */
    private fun firstStep(): Int =
        if (packRepository.getObservation().gifts.isEmpty()) STEP_SKILLS else STEP_OBSERVE

    private fun saveCurrentStep() {
        // 관측과 스킬 갯수는 고를 때마다 바로 담긴다
        if (currentStep < 1) return
        if (currentStep <= earlyLast()) {
            val pid = selectedEarlyPackId
            if (!pid.isNullOrBlank()) {
                earlyPlans[currentStep] = FloorPlan(
                    floor = currentStep,
                    packId = pid,
                    giftIds = selectedEarlyGiftIds.toList()
                )
                for (laterFloor in (currentStep + 1)..earlyLast()) {
                    if (earlyPlans[laterFloor]?.packId == pid) {
                        earlyPlans.remove(laterFloor)
                    }
                }
                midSelections.remove(pid)
                if (focusedMidPackId == pid) focusedMidPackId = midSelections.keys.lastOrNull()
                extremeSelections.remove(pid)
                if (focusedExtremePackId == pid) focusedExtremePackId = extremeSelections.keys.lastOrNull()
            } else {
                earlyPlans.remove(currentStep)
            }
        } else if (currentStep == STEP_MID_POOL) {
            for (pid in midSelections.keys) {
                extremeSelections.remove(pid)
                if (focusedExtremePackId == pid) focusedExtremePackId = extremeSelections.keys.lastOrNull()
            }
        }
    }

    private fun saveFinalPresetAndFinish() {
        val usedIds = mutableSetOf<String>()
        val finalPlans = mutableListOf<FloorPlan>()

        for (fl in 1..earlyLast()) {
            earlyPlans[fl]?.let {
                finalPlans.add(it)
                usedIds.add(it.packId)
            }
        }

        var midFloor = 5
        if (!isNormal) for ((packId, giftIds) in midSelections) {
            if (midFloor > 10) break
            if (!usedIds.add(packId)) continue
            finalPlans.add(FloorPlan(floor = midFloor, packId = packId, giftIds = giftIds.toList()))
            midFloor++
        }

        var extremeFloor = 11
        if (!isNormal) for ((packId, giftIds) in extremeSelections) {
            if (extremeFloor > 15) break
            if (!usedIds.add(packId)) continue
            finalPlans.add(FloorPlan(floor = extremeFloor, packId = packId, giftIds = giftIds.toList()))
            extremeFloor++
        }

        routeRepository.saveSlot(
            slotIndex,
            RoutePreset(
                slotIndex = slotIndex,
                name = routeName,
                maxFloor = if (isNormal) 5 else 15,
                difficultyRaw = if (isNormal) "normal" else "hard",
                floors = finalPlans,
                observedRaw = observedIds.toList(),
                skillCountsRaw = skillTargets.map { t ->
                    t?.toList()?.takeIf { Sinners.isValidSkills(it) }
                }.takeIf { list -> list.any { it != null } }
            )
        )
        routeRepository.setSelectedSlotIndex(slotIndex)
        finish()
    }

    private fun updateStepHeader() {
        binding.tvWizardFloor.text = when {
            currentStep == STEP_OBSERVE ->
                "관측 (${observedIds.size} / ${packRepository.getObservation().maxSelect})"
            currentStep == STEP_SKILLS -> "스킬 갯수"
            currentStep <= earlyLast() -> "${currentStep}층"
            currentStep == STEP_MID_POOL -> "5~10층 (${midSelections.size} / $MAX_MID_PACKS)"
            else -> "11~15층 (${extremeSelections.size} / $MAX_EXTREME_PACKS)"
        }
    }

    private fun loadStep(step: Int) {
        currentStep = step
        updateStepHeader()

        if (currentStep == STEP_OBSERVE) {
            binding.btnWizardPrev.visibility = View.GONE
            binding.btnWizardNext.text = "다음"
            renderObservation()
            binding.scrollPackList.post { binding.scrollPackList.scrollTo(0, 0) }
            return
        }
        if (currentStep == STEP_SKILLS) {
            binding.btnWizardPrev.visibility = if (currentStep == firstStep()) View.GONE else View.VISIBLE
            binding.btnWizardNext.text = "다음 층"
            renderSkillCounts()
            binding.scrollPackList.post { binding.scrollPackList.scrollTo(0, 0) }
            return
        }

        when {
            currentStep <= earlyLast() -> {
                val saved = earlyPlans[currentStep]
                selectedEarlyPackId = saved?.packId
                selectedEarlyGiftIds.clear()
                if (saved != null) selectedEarlyGiftIds.addAll(saved.giftIds)
            }
            currentStep == STEP_MID_POOL -> {
                val earlyUsed = earlyPlans.values.map { it.packId }.toSet()
                earlyUsed.forEach { midSelections.remove(it) }
                if (focusedMidPackId == null || !midSelections.containsKey(focusedMidPackId)) {
                    focusedMidPackId = midSelections.keys.lastOrNull()
                }
            }
            else -> {
                val prevUsed = earlyPlans.values.map { it.packId }.toSet() + midSelections.keys
                prevUsed.forEach { extremeSelections.remove(it) }
                if (focusedExtremePackId == null || !extremeSelections.containsKey(focusedExtremePackId)) {
                    focusedExtremePackId = extremeSelections.keys.lastOrNull()
                }
            }
        }

        val isFirst = currentStep == firstStep()
        val isLast = currentStep == lastStep()
        binding.btnWizardPrev.visibility = if (isFirst) View.GONE else View.VISIBLE
        binding.btnWizardNext.text = if (isLast) "완료" else "다음 층"

        renderPackGrid()
        renderGiftIcons()
        binding.scrollPackList.post { binding.scrollPackList.scrollTo(0, 0) }
    }

    private fun getAvailablePacksForCurrentStep(): List<PackData> {
        val all = packRepository.getAllPacks()
        return when {
            currentStep <= earlyLast() -> {
                val excluded = (1 until currentStep).mapNotNull { earlyPlans[it]?.packId }.toSet()
                all.filter { floorsOf(it).contains(currentStep) && it.packId !in excluded }
            }
            currentStep == STEP_MID_POOL -> {
                val excluded = (1..earlyLast()).mapNotNull { earlyPlans[it]?.packId }.toSet()
                all.filter { pack -> floorsOf(pack).any { it in 5..10 } && pack.packId !in excluded }
            }
            else -> {
                val excluded = (1..earlyLast()).mapNotNull { earlyPlans[it]?.packId }.toSet() + midSelections.keys
                all.filter { pack -> floorsOf(pack).any { it in 11..15 } && pack.packId !in excluded }
            }
        }
    }

    private fun computeGridColumns(gapPx: Int): Int {
        val containerW = binding.layoutPackList.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - dp(56))
        val targetCellPx = dp(TARGET_CARD_WIDTH_DP)
        return ((containerW + gapPx) / (targetCellPx + gapPx)).coerceAtLeast(MIN_GRID_COLUMNS)
    }

    private fun resolveChapterSection(pack: PackData): String =
        PACK_CHAPTER_MAP[pack.packName] ?: "기타"

    private fun appendPackRows(container: LinearLayout, packs: List<PackData>, gen: Int, gap: Int, cols: Int) {
        var idx = 0
        while (idx < packs.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = gap
                }
            }

            for (col in 0 until cols) {
                val packIndex = idx + col
                if (packIndex < packs.size) {
                    val pack = packs[packIndex]
                    val card = createPackCard(pack, gen)
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col < cols - 1) marginEnd = gap
                    }
                    card.layoutParams = lp
                    row.addView(card)
                } else {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            if (col < cols - 1) marginEnd = gap
                        }
                    }
                    row.addView(spacer)
                }
            }

            container.addView(row)
            idx += cols
        }
    }

    private fun renderPackGrid() {
        renderGeneration++
        val gen = renderGeneration
        val container = binding.layoutPackList
        container.removeAllViews()
        currentPackCards.clear()

        val floorPacks = getAvailablePacksForCurrentStep()
        val gap = if (!isNormal && currentStep == STEP_EXTREME_POOL) dp(9) else dp(7)
        val cols = computeGridColumns(gap)

        val sections: List<Pair<String, List<PackData>>> = if (!isNormal && currentStep == STEP_EXTREME_POOL) {
            val railwayPacks = floorPacks.filter {
                resolveChapterSection(it) == "거울굴절철도" || it.packName.contains("호선")
            }
            val railwayIds = railwayPacks.map { it.packId }.toSet()
            val extremePacks = floorPacks.filter { !railwayIds.contains(it.packId) }
            listOf(
                "거울굴절철도" to railwayPacks,
                "익스트림 팩" to extremePacks
            )
        } else {
            val grouped = floorPacks.groupBy { resolveChapterSection(it) }
            CHAPTER_ORDER.map { title -> title to grouped[title].orEmpty() }
        }

        var renderedSections = 0
        for ((sectionTitle, sectionPacks) in sections) {
            if (sectionPacks.isEmpty()) continue

            addSectionHeader(container, sectionTitle, first = renderedSections == 0)
            renderedSections++

            appendPackRows(container, sectionPacks, gen, gap, cols)
        }
    }

    /** 팩 목록의 챕터 제목 줄. 관측 기프트의 등급 제목에도 쓴다. */
    private fun addSectionHeader(container: LinearLayout, title: String, first: Boolean) {
        container.addView(TextView(this).apply {
            text = title
            textSize = 18f
            typeface = runCatching { ResourcesCompat.getFont(this@RouteWizardActivity, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
            setTextColor(Color.parseColor("#E6C07B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = if (first) dp(2) else dp(14)
                bottomMargin = dp(4)
            }
        })
        container.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                bottomMargin = dp(9)
            }
            setBackgroundColor(Color.parseColor("#55C89B54"))
        })
    }

    private fun createPackCard(pack: PackData, gen: Int): LinearLayout {
        val cornerPx = dp(6).toFloat()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipToOutline = true
            isClickable = true
            isFocusable = true
        }

        val imageFrame = PortraitCardFrame(this, PACK_CARD_ASPECT_RATIO, 1.0f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#2A1E19"),
                    Color.parseColor("#140E0C")
                )
            )
        }

        val fallbackView = buildPackFallbackArt(pack)
        imageFrame.addView(fallbackView)

        val packImageView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        imageFrame.addView(packImageView)

        val selectOverlay = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#33B71C1C"))
            visibility = View.GONE
        }
        imageFrame.addView(selectOverlay)

        val badgeView = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                val m = dp(3)
                setMargins(m, m, m, m)
            }
            textSize = 14f
            typeface = runCatching { ResourcesCompat.getFont(this@RouteWizardActivity, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
            setTextColor(Color.parseColor("#FFF6E5"))
            setPadding(dp(4), dp(1), dp(4), dp(1))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC8A1C21"))
                setStroke(dp(1), Color.parseColor("#F0C878"))
                cornerRadius = dp(4).toFloat()
            }
            visibility = View.GONE
        }
        imageFrame.addView(badgeView)

        uiScope.launch {
            val bmp = withContext(Dispatchers.IO) { packRepository.loadPackImageRemoteOrCache(pack) }
            if (gen == renderGeneration && bmp != null) {
                packImageView.setImageBitmap(bmp)
                packImageView.visibility = View.VISIBLE
                fallbackView.visibility = View.GONE
            }
        }

        val labelView = TextView(this).apply {
            text = pack.packName
            textSize = 14f
            minLines = 2
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            minHeight = dp(30)
            setPadding(dp(3), dp(3), dp(3), dp(4))
            setLineSpacing(0f, 1.05f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        card.addView(imageFrame)
        card.addView(labelView)

        val refs = PackCardRefs(
            packId = pack.packId,
            cardView = card,
            labelView = labelView,
            selectOverlay = selectOverlay,
            badgeView = badgeView
        )
        currentPackCards.add(refs)
        updateCardSelectionVisual(refs)

        LimbusButtonEffects.attachFlameEffectToView(card, cornerPx)
        card.setOnClickListener {
            onPackCardClicked(pack)
        }

        return card
    }

    /**
     * 현재 프리셋의 다른 선택된 팩들에서 이미 체크해 둔 에고기프트 ID 전체를 모읍니다.
     */
    private fun collectAllSelectedGiftIds(excludePackId: String? = null): Set<String> {
        val result = mutableSetOf<String>()
        for (fl in 1..earlyLast()) {
            if (currentStep == fl) {
                val pid = selectedEarlyPackId
                if (!pid.isNullOrBlank() && pid != excludePackId) {
                    result.addAll(selectedEarlyGiftIds)
                }
            } else {
                val fp = earlyPlans[fl]
                if (fp != null && fp.packId != excludePackId) {
                    result.addAll(fp.giftIds)
                }
            }
        }
        for ((pid, gifts) in midSelections) {
            if (pid != excludePackId) result.addAll(gifts)
        }
        for ((pid, gifts) in extremeSelections) {
            if (pid != excludePackId) result.addAll(gifts)
        }
        return result
    }

    /**
     * 동일한 에고기프트를 공유하는 다른 선택된 팩(예: 원본/복각)이 있으면 선택/해제 상태를 함께 동기화합니다.
     */
    private fun syncSharedGiftAcrossSelectedPacks(giftId: String, isSelected: Boolean, sourcePackId: String?) {
        fun packHasGift(packId: String?): Boolean {
            if (packId.isNullOrBlank() || packId == sourcePackId) return false
            return packRepository.getPackById(packId)?.gifts?.any { it.id == giftId } == true
        }

        for (fl in 1..earlyLast()) {
            if (currentStep == fl) {
                if (packHasGift(selectedEarlyPackId)) {
                    if (isSelected) selectedEarlyGiftIds.add(giftId) else selectedEarlyGiftIds.remove(giftId)
                }
            } else {
                val fp = earlyPlans[fl]
                if (fp != null && packHasGift(fp.packId)) {
                    val updated = fp.giftIds.toMutableSet()
                    if (isSelected) updated.add(giftId) else updated.remove(giftId)
                    earlyPlans[fl] = fp.copy(giftIds = updated.toList())
                }
            }
        }
        for ((pid, gifts) in midSelections) {
            if (packHasGift(pid)) {
                if (isSelected) gifts.add(giftId) else gifts.remove(giftId)
            }
        }
        for ((pid, gifts) in extremeSelections) {
            if (packHasGift(pid)) {
                if (isSelected) gifts.add(giftId) else gifts.remove(giftId)
            }
        }
    }

    private fun onPackCardClicked(pack: PackData) {
        when {
            currentStep <= earlyLast() -> {
                if (selectedEarlyPackId == pack.packId) {
                    selectedEarlyPackId = null
                    selectedEarlyGiftIds.clear()
                } else {
                    selectedEarlyPackId = pack.packId
                    selectedEarlyGiftIds.clear()
                    val packGiftIds = pack.gifts.map { it.id }.toSet()
                    val inherited = collectAllSelectedGiftIds(excludePackId = pack.packId).intersect(packGiftIds)
                    selectedEarlyGiftIds.addAll(inherited)
                }
            }
            currentStep == STEP_MID_POOL -> {
                handleMultiPoolClick(
                    pack = pack,
                    poolMap = midSelections,
                    maxCount = MAX_MID_PACKS,
                    label = "5~10층",
                    getFocused = { focusedMidPackId },
                    setFocused = { focusedMidPackId = it }
                )
            }
            else -> {
                handleMultiPoolClick(
                    pack = pack,
                    poolMap = extremeSelections,
                    maxCount = MAX_EXTREME_PACKS,
                    label = "11~15층",
                    getFocused = { focusedExtremePackId },
                    setFocused = { focusedExtremePackId = it }
                )
            }
        }
        refreshPackSelectionVisuals()
        renderGiftIcons()
        if (currentFocusedPackId() == pack.packId) {
            ensurePackCardVisible(pack.packId)
        }
    }

    private fun ensurePackCardVisible(packId: String) {
        val cardView = currentPackCards.firstOrNull { it.packId == packId }?.cardView ?: return
        ensureViewVisible(cardView)
    }

    /**
     * 고른 칸이 목록 안에서 다 보이도록 스크롤한다. 아래 띠가 새로 나타나 목록이
     * 줄어드는 경우도 있으므로 레이아웃이 끝난 뒤에 잰다.
     */
    private fun ensureViewVisible(cardView: View) {
        binding.scrollPackList.post {
            if (isFinishing || isDestroyed) return@post
            if (!cardView.isAttachedToWindow) return@post
            val scroll = binding.scrollPackList
            val rect = android.graphics.Rect(0, 0, cardView.width, cardView.height)
            runCatching {
                scroll.offsetDescendantRectToMyCoords(cardView, rect)
            }.onFailure { return@post }
            val marginBottom = dp(12)
            val marginTop = dp(8)
            val visibleTop = scroll.scrollY
            val visibleBottom = scroll.scrollY + scroll.height
            if (rect.bottom + marginBottom > visibleBottom) {
                val targetY = (rect.bottom + marginBottom - scroll.height).coerceAtLeast(0)
                scroll.smoothScrollTo(0, targetY)
            } else if (rect.top - marginTop < visibleTop) {
                val targetY = (rect.top - marginTop).coerceAtLeast(0)
                scroll.smoothScrollTo(0, targetY)
            }
        }
    }

    private fun handleMultiPoolClick(
        pack: PackData,
        poolMap: LinkedHashMap<String, MutableSet<String>>,
        maxCount: Int,
        label: String,
        getFocused: () -> String?,
        setFocused: (String?) -> Unit
    ) {
        val alreadySelected = poolMap.containsKey(pack.packId)
        if (!alreadySelected) {
            if (poolMap.size >= maxCount) {
                Toast.makeText(this, "$label 팩은 최대 ${maxCount}개까지 선택할 수 있습니다.", Toast.LENGTH_SHORT).show()
                return
            }
            val packGiftIds = pack.gifts.map { it.id }.toSet()
            val inherited = collectAllSelectedGiftIds(excludePackId = pack.packId).intersect(packGiftIds)
            poolMap[pack.packId] = inherited.toMutableSet()
            setFocused(pack.packId)
        } else if (getFocused() != pack.packId && pack.gifts.isNotEmpty()) {
            setFocused(pack.packId)
        } else {
            poolMap.remove(pack.packId)
            setFocused(poolMap.keys.lastOrNull())
        }
        updateStepHeader()
    }

    private fun buildPackFallbackArt(pack: PackData): View {
        val root = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.TOP
            )
            setBackgroundColor(Color.parseColor("#66C89B54"))
        }
        root.addView(topBar)

        val badge = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            val fl = floorsOf(pack)
            val minF = fl.minOrNull() ?: currentStep
            val maxF = fl.maxOrNull() ?: currentStep
            text = if (minF == maxF) "${minF}F" else "${minF}-${maxF}F"
            textSize = 17f
            setTypeface(null, Typeface.NORMAL)
            setTextColor(Color.parseColor("#88D4AF6A"))
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#44120D0B"))
                setStroke(dp(1), Color.parseColor("#44C89B54"))
                cornerRadius = dp(4).toFloat()
            }
        }
        root.addView(badge)

        return root
    }

    private fun refreshPackSelectionVisuals() {
        for (refs in currentPackCards) {
            updateCardSelectionVisual(refs)
        }
    }

    private fun updateCardSelectionVisual(refs: PackCardRefs) {
        val cornerPx = dp(6).toFloat()
        val isSelected: Boolean
        val isFocused: Boolean
        val giftCount: Int

        when {
            currentStep <= earlyLast() -> {
                isSelected = refs.packId == selectedEarlyPackId
                isFocused = isSelected
                giftCount = if (isSelected) selectedEarlyGiftIds.size else 0
            }
            currentStep == STEP_MID_POOL -> {
                val gifts = midSelections[refs.packId]
                isSelected = gifts != null
                isFocused = isSelected && refs.packId == focusedMidPackId
                giftCount = gifts?.size ?: 0
            }
            else -> {
                val gifts = extremeSelections[refs.packId]
                isSelected = gifts != null
                isFocused = isSelected && refs.packId == focusedExtremePackId
                giftCount = gifts?.size ?: 0
            }
        }

        val strokeDp = if (isSelected) 2 else 1
        val strokeColor = when {
            isFocused -> Color.parseColor("#FFD97D")
            isSelected -> Color.parseColor("#C89B54")
            else -> Color.parseColor("#558C6B3B")
        }
        val labelBg = when {
            isFocused -> Color.parseColor("#8A1C21")
            isSelected -> Color.parseColor("#5A161A")
            else -> Color.parseColor("#E616110F")
        }

        refs.cardView.background = GradientDrawable().apply {
            setColor(if (isSelected) labelBg else Color.parseColor("#E61A1412"))
            setStroke(dp(strokeDp), strokeColor)
            cornerRadius = cornerPx
        }
        refs.cardView.setPadding(dp(strokeDp), dp(strokeDp), dp(strokeDp), dp(strokeDp))
        refs.labelView.setBackgroundColor(labelBg)
        refs.labelView.setTextColor(
            if (isSelected) Color.parseColor("#FFF6E5") else Color.parseColor("#DFC8A2")
        )
        refs.labelView.setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
        refs.selectOverlay.visibility = if (isSelected) View.VISIBLE else View.GONE

        if (isSelected && !isNormal && currentStep >= STEP_MID_POOL) {
            refs.badgeView.visibility = View.VISIBLE
            refs.badgeView.text = if (giftCount > 0) "✓ $giftCount" else "✓"
        } else {
            refs.badgeView.visibility = View.GONE
        }
    }

    private fun currentFocusedPackId(): String? = when {
        currentStep <= earlyLast() -> selectedEarlyPackId
        currentStep == STEP_MID_POOL -> focusedMidPackId
        else -> focusedExtremePackId
    }

    private fun renderGiftIcons() {
        val activePackId = currentFocusedPackId()
        val activeGiftSet: MutableSet<String>? = when {
            currentStep <= earlyLast() -> if (selectedEarlyPackId != null) selectedEarlyGiftIds else null
            currentStep == STEP_MID_POOL -> focusedMidPackId?.let { midSelections[it] }
            else -> focusedExtremePackId?.let { extremeSelections[it] }
        }

        val pack: PackData? = packRepository.getPackById(activePackId)
        val container = binding.layoutGiftIcons
        container.removeAllViews()

        if (pack == null || pack.gifts.isEmpty() || activeGiftSet == null) {
            binding.scrollGiftIcons.visibility = View.GONE
            return
        }

        binding.scrollGiftIcons.visibility = View.VISIBLE
        val size = dp(54)

        for (gift in pack.gifts) {
            val isTarget = activeGiftSet.contains(gift.id)
            // 테두리는 인격 그림 금테. 목표로 찍은 칸만 바닥을 칠하고 나머지는 띠 색이 비친다.
            val cellBg = ChamferFillDrawable(resources.displayMetrics.density, giftCellFill(isTarget))
            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = dp(8)
                }
                background = cellBg
            }

            val tv = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                text = gift.name.take(3)
                textSize = 14.5f
                setTextColor(if (isTarget) Color.parseColor("#FFF4CC") else Color.parseColor("#F0E6D2"))
            }
            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ).apply {
                    val inset = dp(2)
                    setMargins(inset, inset, inset, inset)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                clearColorFilter()
                visibility = View.GONE
            }
            val starBadge = ImageView(this).apply {
                setImageResource(R.drawable.ic_gift_target_star)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(2)
                    marginEnd = dp(2)
                }
                visibility = if (isTarget) View.VISIBLE else View.GONE
            }
            cell.addView(tv)
            cell.addView(iv)
            cell.addView(starBadge)

            attachFlameWithIdentityFrame(cell)
            cell.setOnClickListener {
                val nowSelected = if (activeGiftSet.contains(gift.id)) {
                    activeGiftSet.remove(gift.id)
                    false
                } else {
                    activeGiftSet.add(gift.id)
                    true
                }
                cellBg.setColor(giftCellFill(nowSelected))
                tv.setTextColor(if (nowSelected) Color.parseColor("#FFF4CC") else Color.parseColor("#F0E6D2"))
                if (nowSelected) {
                    starBadge.visibility = View.VISIBLE
                    starBadge.scaleX = 0.2f
                    starBadge.scaleY = 0.2f
                    starBadge.animate().cancel()
                    starBadge.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(OvershootInterpolator(2.8f))
                        .start()
                } else {
                    starBadge.visibility = View.GONE
                }
                val peak = if (nowSelected) 1.13f else 0.90f
                cell.animate().cancel()
                cell.animate()
                    .scaleX(peak)
                    .scaleY(peak)
                    .setDuration(90L)
                    .withEndAction {
                        cell.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(220L)
                            .setInterpolator(OvershootInterpolator(2.6f))
                            .start()
                    }
                    .start()
                syncSharedGiftAcrossSelectedPacks(gift.id, nowSelected, activePackId)
                refreshPackSelectionVisuals()
            }

            val cachedBmp = packRepository.loadGiftIcon(gift)
            if (cachedBmp != null) {
                iv.setImageBitmap(cachedBmp)
                iv.visibility = View.VISIBLE
                tv.visibility = View.GONE
            } else {
                val packIdAtLaunch = activePackId
                uiScope.launch {
                    val remoteBmp = withContext(Dispatchers.IO) {
                        packRepository.loadGiftIconRemoteOrCache(gift)
                    }
                    if (remoteBmp != null && currentFocusedPackId() == packIdAtLaunch) {
                        iv.setImageBitmap(remoteBmp)
                        iv.visibility = View.VISIBLE
                        tv.visibility = View.GONE
                    }
                }
            }

            container.addView(cell)
        }
    }

    // ───────────────────────── 관측 기프트 ─────────────────────────

    private class ObserveCellRefs(
        val giftId: String,
        val cell: View,
        val bg: ChamferFillDrawable,
        val star: ImageView
    )

    private val observeCells = mutableListOf<ObserveCellRefs>()
    private val observeTabs = mutableListOf<Pair<String, TextView>>()

    /**
     * 게임 관측창과 같은 키워드 묶음을 탭으로 두고, 고른 묶음의 기프트를 격자로 깐다.
     * 고른 기프트는 아래 띠에 모인다. 띠의 기프트를 누르면 뺀다.
     */
    private fun renderObservation() {
        renderGeneration++
        val gen = renderGeneration
        val container = binding.layoutPackList
        container.removeAllViews()
        currentPackCards.clear()
        observeCells.clear()
        observeTabs.clear()

        val obs = packRepository.getObservation()
        val groups = obs.groups.filter { it.giftIds.isNotEmpty() }
        if (groups.isEmpty()) return
        val keyword = observeKeyword?.takeIf { k -> groups.any { it.keyword == k } }
            ?: groups.firstOrNull { g -> g.giftIds.any { it in observedIds } }?.keyword
            ?: groups.first().keyword
        observeKeyword = keyword

        // 탭은 틀 폭에 맞춰 두 줄로 고르게 나눈다(11개면 6 + 5). 칸 폭은 두 줄 모두 같다.
        val tabGap = dp(6)
        val tabCols = (groups.size + 1) / 2
        val tabBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        for (start in groups.indices step tabCols) {
            val tabRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (start > 0) topMargin = tabGap }
            }
            for (col in 0 until tabCols) {
                val lp = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    if (col < tabCols - 1) marginEnd = tabGap
                }
                val group = groups.getOrNull(start + col)
                if (group == null) {
                    tabRow.addView(View(this).also { it.layoutParams = lp })
                    continue
                }
                val tab = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = 14f
                    maxLines = 1
                    setPadding(0, 0, 0, 0)
                    layoutParams = lp
                    LimbusButtonEffects.attachFlameEffectToView(this, dp(6).toFloat())
                    setOnClickListener {
                        if (observeKeyword != group.keyword) {
                            observeKeyword = group.keyword
                            renderObservation()
                            binding.scrollPackList.scrollTo(0, 0)
                        }
                    }
                }
                observeTabs += group.keyword to tab
                tabRow.addView(tab)
            }
            tabBlock.addView(tabRow)
        }
        container.addView(tabBlock)
        paintObserveTabs()

        val gifts = groups.first { it.keyword == keyword }.giftIds
            .mapNotNull { packRepository.getObservationGift(it) }
        // 팩 카드 격자의 두 배 열. 칸이 가로세로 절반쯤 된다.
        val gap = dp(5)
        val cols = computeGridColumns(dp(7)) * 2
        // 등급별로 나눠 3등급부터 깐다. 등급을 모르는 기프트는 맨 뒤에 둔다.
        val byTier = gifts.groupBy { it.tier }
        val tierOrder = byTier.keys.sortedWith(compareByDescending<Int?> { it ?: Int.MIN_VALUE })
        tierOrder.forEachIndexed { i, tier ->
            addSectionHeader(container, if (tier != null) "${tier}등급" else "기타", first = i == 0)
            val tierGifts = byTier[tier].orEmpty()
            var idx = 0
            while (idx < tierGifts.size) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = gap }
                }
                for (col in 0 until cols) {
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col < cols - 1) marginEnd = gap
                    }
                    val gift = tierGifts.getOrNull(idx + col)
                    row.addView(
                        if (gift != null) createObserveCell(gift, gen).also { it.layoutParams = lp }
                        else View(this).also { it.layoutParams = lp }
                    )
                }
                container.addView(row)
                idx += cols
            }
        }
        renderObservedStrip()
    }

    private fun paintObserveTabs() {
        val obs = packRepository.getObservation()
        for ((keyword, tab) in observeTabs) {
            val on = keyword == observeKeyword
            val group = obs.groups.firstOrNull { it.keyword == keyword }
            val picked = group?.giftIds?.count { it in observedIds } ?: 0
            tab.text = if (picked > 0) "${group?.label} $picked" else group?.label.orEmpty()
            // 루트 이름 창의 노말/하드 탭과 같은 모양
            tab.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor(if (on) "#CC8A1C21" else "#33000000"))
                setStroke(dp(if (on) 2 else 1), Color.parseColor(if (on) "#FFD97D" else "#558C6B3B"))
            }
            tab.setTextColor(Color.parseColor(if (on) "#F4DAA2" else if (picked > 0) "#E6C07B" else "#8E7A55"))
            tab.typeface = if (on || picked > 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private fun createObserveCell(gift: ObservationGift, gen: Int): View {
        val picked = gift.id in observedIds
        // 테두리는 기록 화면의 인격 그림과 같은 모따기 금테. 고른 칸만 바닥을 칠한다.
        val bg = ChamferFillDrawable(resources.displayMetrics.density)
        val frame = PortraitCardFrame(this, 1f).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            background = bg
        }
        val fallback = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            gravity = Gravity.CENTER
            text = gift.name.take(2)
            textSize = 10f
            setTextColor(Color.parseColor("#F0E6D2"))
        }
        val iv = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { val m = dp(2); setMargins(m, m, m, m) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        val star = ImageView(this).apply {
            setImageResource(R.drawable.ic_gift_target_star)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(2)
                marginEnd = dp(2)
            }
        }
        frame.addView(fallback)
        frame.addView(iv)
        frame.addView(star)

        frame.contentDescription = gift.name
        val refs = ObserveCellRefs(gift.id, frame, bg, star)
        observeCells += refs
        paintObserveCell(refs, picked)

        attachFlameWithIdentityFrame(frame)
        frame.setOnClickListener { toggleObserved(gift.id, refs) }

        loadObserveIcon(gift) { bmp ->
            if (gen == renderGeneration) {
                iv.setImageBitmap(bmp)
                iv.visibility = View.VISIBLE
                fallback.visibility = View.GONE
            }
        }
        return frame
    }

    private fun paintObserveCell(refs: ObserveCellRefs, picked: Boolean) {
        refs.bg.setColor(giftCellFill(picked))
        refs.star.visibility = if (picked) View.VISIBLE else View.GONE
    }

    private fun toggleObserved(giftId: String, refs: ObserveCellRefs?) {
        val max = packRepository.getObservation().maxSelect
        val nowPicked = if (giftId in observedIds) {
            observedIds.remove(giftId)
            false
        } else {
            if (observedIds.size >= max) {
                Toast.makeText(this, "최대 ${max}개", Toast.LENGTH_SHORT).show()
                return
            }
            observedIds.add(giftId)
            true
        }
        (refs ?: observeCells.firstOrNull { it.giftId == giftId })?.let { r ->
            paintObserveCell(r, nowPicked)
            if (nowPicked) {
                r.star.scaleX = 0.2f
                r.star.scaleY = 0.2f
                r.star.animate().cancel()
                r.star.animate().scaleX(1f).scaleY(1f).setDuration(240L)
                    .setInterpolator(OvershootInterpolator(2.8f)).start()
            }
            val peak = if (nowPicked) 1.13f else 0.90f
            r.cell.animate().cancel()
            r.cell.animate().scaleX(peak).scaleY(peak).setDuration(90L).withEndAction {
                r.cell.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                    .setInterpolator(OvershootInterpolator(2.6f)).start()
            }.start()
        }
        updateStepHeader()
        paintObserveTabs()
        renderObservedStrip()
        // 아래 띠가 나타나 목록이 줄어도 방금 누른 칸이 가려지지 않게
        (refs ?: observeCells.firstOrNull { it.giftId == giftId })?.let { ensureViewVisible(it.cell) }
    }

    /** 고른 관측 기프트를 아래 띠에 모은다. 앞에 별빛 비용을 붙인다. */
    private fun renderObservedStrip() {
        val strip = binding.layoutGiftIcons
        strip.removeAllViews()
        if (observedIds.isEmpty()) {
            binding.scrollGiftIcons.visibility = View.GONE
            return
        }
        binding.scrollGiftIcons.visibility = View.VISIBLE
        packRepository.getObservation().starlightCosts.getOrNull(observedIds.size - 1)?.let { cost ->
            strip.addView(TextView(this).apply {
                text = "별빛 $cost"
                textSize = 14f
                typeface = runCatching { ResourcesCompat.getFont(this@RouteWizardActivity, R.font.limbus_title) }
                    .getOrNull() ?: Typeface.DEFAULT
                setTextColor(Color.parseColor("#E6C07B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(10) }
            })
        }
        val size = dp(54)
        val gen = renderGeneration
        for (id in observedIds.toList()) {
            val gift = packRepository.getObservationGift(id) ?: continue
            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(8) }
                background = ChamferFillDrawable(resources.displayMetrics.density, giftCellFill(true))
                contentDescription = gift.name
            }
            val tv = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                text = gift.name.take(3)
                textSize = 14.5f
                setTextColor(Color.parseColor("#FFF4CC"))
            }
            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ).apply { val m = dp(2); setMargins(m, m, m, m) }
                scaleType = ImageView.ScaleType.FIT_CENTER
                visibility = View.GONE
            }
            cell.addView(tv)
            cell.addView(iv)
            attachFlameWithIdentityFrame(cell)
            cell.setOnClickListener { toggleObserved(id, null) }
            loadObserveIcon(gift) { bmp ->
                if (gen == renderGeneration && currentStep == STEP_OBSERVE) {
                    iv.setImageBitmap(bmp)
                    iv.visibility = View.VISIBLE
                    tv.visibility = View.GONE
                }
            }
            strip.addView(cell)
        }
    }

    /** 기프트 칸 바닥. 고른 칸만 따뜻한 색을 깔고, 아니면 칠하지 않아 뒤 판 색이 비친다. */
    private fun giftCellFill(picked: Boolean): Int =
        if (picked) Color.parseColor("#66523912") else Color.TRANSPARENT

    /**
     * 누르는 불꽃과 인격 그림 금테를 함께 씌운다. 불꽃 효과가 foreground 를
     * 차지하므로 그 위에 금테를 겹친다. 불꽃이 테두리 안쪽에서 번지고 금테는 위에 남는다.
     */
    private fun attachFlameWithIdentityFrame(view: View) {
        LimbusButtonEffects.attachFlameEffectToView(view, dp(4).toFloat())
        val frame = IdentityFrameDrawable(resources.displayMetrics.density, fillCorners = false)
        view.foreground = view.foreground?.let { LayerDrawable(arrayOf(it, frame)) } ?: frame
    }

    /** 기기에 없으면 저장소에서 받아 온다. 새 시즌 기프트도 앱 업데이트 없이 보인다. */
    private fun loadObserveIcon(gift: ObservationGift, onLoaded: (android.graphics.Bitmap) -> Unit) {
        val data = gift.asGiftData()
        // 한 묶음에 80개 넘게 깔리므로 풀기는 모두 IO 에서 한다.
        uiScope.launch {
            val bmp = withContext(Dispatchers.IO) { packRepository.loadGiftIconRemoteOrCache(data) }
            if (bmp != null) onLoaded(bmp)
        }
    }

    // ───────────────────────── 수감자별 스킬 갯수 ─────────────────────────

    /**
     * 수감자 12명을 한 줄씩 깔고, 줄마다 1·2·3스킬 갯수를 − / + 로 정한다.
     * 이름을 누르면 켜고 끈다. 켜면 게임 기본값 3·2·1 로 시작한다.
     * 합이 6 이면 + 가 막혀 더 늘지 않는다. 6 보다 작은 줄은 숫자가 붉어지고,
     * 그대로는 다음으로 넘어가지 않는다.
     */
    private fun renderSkillCounts() {
        renderGeneration++
        val container = binding.layoutPackList
        container.removeAllViews()
        currentPackCards.clear()
        binding.layoutGiftIcons.removeAllViews()
        binding.scrollGiftIcons.visibility = View.GONE

        val nameW = dp(76)
        val gap = dp(6)

        // 열 제목
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        head.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(nameW, 1).apply { marginEnd = gap } })
        for (k in 1..3) {
            head.addView(TextView(this).apply {
                text = "${k}스킬"
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = titleTypeface()
                setTextColor(Color.parseColor("#E6C07B"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (k < 3) marginEnd = gap
                }
            })
        }
        container.addView(head)
        container.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(8)
            }
            setBackgroundColor(Color.parseColor("#55C89B54"))
        })

        for (i in 0 until Sinners.COUNT) {
            container.addView(createSkillRow(i, nameW, gap))
        }
    }

    private fun createSkillRow(sinner: Int, nameW: Int, gap: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { bottomMargin = dp(6) }
        }
        val name = TextView(this).apply {
            text = Sinners.NAMES[sinner]
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(nameW, LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginEnd = gap
            }
        }
        row.addView(name)
        LimbusButtonEffects.attachFlameEffectToView(name, dp(6).toFloat())

        val values = mutableListOf<TextView>()
        val minus = mutableListOf<TextView>()
        val plus = mutableListOf<TextView>()

        fun paint() {
            val t = skillTargets[sinner]
            val on = t != null
            // 루트 이름 창의 노말/하드 탭과 같은 켜짐·꺼짐 색
            name.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor(if (on) "#CC8A1C21" else "#33000000"))
                setStroke(dp(if (on) 2 else 1), Color.parseColor(if (on) "#FFD97D" else "#558C6B3B"))
            }
            name.setTextColor(Color.parseColor(if (on) "#F4DAA2" else "#8E7A55"))
            name.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val ok = t != null && t.sum() == Sinners.SKILL_TOTAL
            for (k in 0..2) {
                values[k].text = t?.get(k)?.toString() ?: "-"
                values[k].setTextColor(Color.parseColor(when {
                    t == null -> "#5C4E38"
                    ok -> "#FFF4CC"
                    else -> "#FF6B5A"
                }))
                minus[k].alpha = if (t != null && t[k] > 0) 1f else 0.3f
                // 합이 6 이면 더 늘리지 못한다
                plus[k].alpha = if (t != null && t.sum() < Sinners.SKILL_TOTAL) 1f else 0.3f
            }
        }

        for (k in 0..2) {
            val group = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (k < 2) marginEnd = gap
                }
            }
            val m = stepButton("−")
            val v = TextView(this).apply {
                textSize = 18f
                gravity = Gravity.CENTER
                typeface = titleTypeface()
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
            val p = stepButton("+")
            m.setOnClickListener {
                val t = skillTargets[sinner] ?: return@setOnClickListener
                if (t[k] > 0) { t[k]--; paint() }
            }
            p.setOnClickListener {
                val t = skillTargets[sinner] ?: return@setOnClickListener
                if (t.sum() < Sinners.SKILL_TOTAL) { t[k]++; paint() }
            }
            group.addView(m)
            group.addView(v)
            group.addView(p)
            values += v
            minus += m
            plus += p
            row.addView(group)
        }

        name.setOnClickListener {
            skillTargets[sinner] = if (skillTargets[sinner] == null) Sinners.DEFAULT_SKILLS.toIntArray() else null
            paint()
        }
        paint()
        return row
    }

    /** − / + 버튼. 탭 모양은 노말/하드 탭의 꺼진 쪽과 같다. */
    private fun stepButton(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 17f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#E6C07B"))
        background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(Color.parseColor("#33000000"))
            setStroke(dp(1), Color.parseColor("#558C6B3B"))
        }
        layoutParams = LinearLayout.LayoutParams(dp(28), dp(32))
        LimbusButtonEffects.attachFlameEffectToView(this, dp(6).toFloat())
    }

    private fun titleTypeface(): Typeface =
        runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
}
