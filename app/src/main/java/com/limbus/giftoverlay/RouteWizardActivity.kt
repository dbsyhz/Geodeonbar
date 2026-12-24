package com.limbus.giftoverlay

import com.limbus.giftoverlay.records.KeywordMark
import com.limbus.giftoverlay.records.TierMark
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
import android.util.TypedValue
import com.limbus.giftoverlay.util.SkillDialView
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
        internal const val MIN_GRID_COLUMNS = 4
        internal const val TARGET_CARD_WIDTH_DP = 64
        internal const val PACK_CARD_ASPECT_RATIO = 1.32f
        internal const val STEP_SKILLS = -1       // 수감자별 1·2·3스킬 목표 갯수
        internal const val STEP_OBSERVE = 0       // 판 시작 관측 기프트 (최대 3개)

        /** 수감자 번호 순서의 기본 인격 그림(영문 위키 LCB Sinner 카드, 0.8 비율로 자름) */
        internal val SINNER_IMAGES = intArrayOf(
            R.drawable.sinner_01, R.drawable.sinner_02, R.drawable.sinner_03,
            R.drawable.sinner_04, R.drawable.sinner_05, R.drawable.sinner_06,
            R.drawable.sinner_07, R.drawable.sinner_08, R.drawable.sinner_09,
            R.drawable.sinner_10, R.drawable.sinner_11, R.drawable.sinner_12
        )

        internal val OFF_PORTRAIT_FILTER =
            android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
        internal const val STEP_MID_POOL = 6      // 6~10층 (최대 5개, 챕터 구분 O)
        internal const val STEP_EXTREME_POOL = 7  // 11~15층 (최대 5개, 구분 없이 한 목록)
        internal const val MAX_MID_PACKS = 5
        internal const val MAX_EXTREME_PACKS = 5

    }

    internal data class PackCardRefs(
        val packId: String,
        val cardView: LinearLayout,
        val labelView: TextView,
        val selectOverlay: View,
        val badgeView: TextView
    )

    internal class PortraitCardFrame(
        context: Context,
        internal val heightRatio: Float,
        internal val widthScale: Float = 1.0f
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

    internal lateinit var binding: ActivityRouteWizardBinding
    internal lateinit var packRepository: PackRepository
    internal lateinit var routeRepository: RoutePresetRepository
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    internal var slotIndex: Int = 0
    internal var routeName: String = ""
    internal var maxFloor: Int = 15
    /** 노말은 5층에서 끝나고 층마다 하나씩 고른다. 하드도 5층까지는 하나씩, 6~10층과 11~15층은 묶어 고른다. */
    internal var difficulty: Difficulty = Difficulty.HARD
    internal var currentStep: Int = STEP_SKILLS // -1 = 스킬 갯수, 0 = 관측, 1..5 = 개별 층, 6 = 6~10층(5개), 7 = 11~15층(5개)
    internal var renderGeneration: Int = 0

    // 1~5층 개별 선택
    internal val earlyPlans = mutableMapOf<Int, FloorPlan>()
    internal var selectedEarlyPackId: String? = null
    internal val selectedEarlyGiftIds = linkedSetOf<String>()

    // 6~10층 최대 5개 일괄 선택. 고른 순서가 층이다.
    internal val midSelections = linkedMapOf<String, MutableSet<String>>()
    internal var focusedMidPackId: String? = null

    // 11~15층 최대 5개 일괄 선택
    internal val extremeSelections = linkedMapOf<String, MutableSet<String>>()

    /**
     * 5~15층 묶음에서 뺀 팩의 기프트 선택. 순서를 바꾸려고 뺐다가 다시 고르면 되살린다.
     * 마법사를 닫으면 버린다.
     */
    internal val removedPoolGifts = mutableMapOf<String, Set<String>>()
    internal var focusedExtremePackId: String? = null

    internal val currentPackCards = mutableListOf<PackCardRefs>()

    // 수감자별 1·2·3스킬 목표 갯수. null 이면 정하지 않은 수감자.
    internal val skillTargets = arrayOfNulls<IntArray>(Sinners.COUNT)

    // 관측 기프트. 고른 순서를 지킨다.
    internal val observedIds = linkedSetOf<String>()
    internal var observeKeyword: String? = null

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
                fp.floor in 6..10 -> if (midSelections.size < MAX_MID_PACKS && fp.packId.isNotBlank() && !midSelections.containsKey(fp.packId)) {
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

    internal val isNormal get() = difficulty == Difficulty.NORMAL

    /** 층마다 하나씩 고르는 구간의 마지막 층. 노말은 5층까지가 전부다. */
    /**
     * 하나씩 고르는 마지막 층. 예전 하드는 4층까지였고 5층은 5~10층 묶음의 첫 번째였다.
     * 묶음은 고른 순서대로 5층, 6층… 으로 저장됐으므로, 예전 루트를 열면 묶음에서
     * 처음 고른 팩이 그대로 5층 팩이 된다.
     */
    internal fun earlyLast(): Int = 5

    internal fun lastStep(): Int = if (isNormal) 5 else STEP_EXTREME_POOL

    internal fun floorsOf(pack: PackData): List<Int> = when (difficulty) {
        Difficulty.NORMAL -> pack.floorsNormal.ifEmpty { pack.floors }
        else -> pack.floorsHard.ifEmpty { pack.floors }
    }



    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    internal fun setupButtons() {
        binding.btnWizardCancel.setOnClickListener {
            finish()
        }

        binding.btnWizardPrev.setOnClickListener {
            if (currentStep > firstStep()) {
                saveCurrentStep()
                loadStep(stepAfter(currentStep, -1))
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
                loadStep(stepAfter(currentStep, +1))
            } else {
                saveFinalPresetAndFinish()
            }
        }
    }

    /** 스킬 갯수가 첫 단계, 그다음 관측. */
    internal fun firstStep(): Int = STEP_SKILLS

    /** 앞뒤 단계. 관측 목록을 못 불러왔으면 관측 단계를 건너뛴다. */
    internal fun stepAfter(step: Int, dir: Int): Int {
        val next = step + dir
        return if (next == STEP_OBSERVE && packRepository.getObservation().gifts.isEmpty()) next + dir else next
    }

    internal fun saveCurrentStep() {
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

    internal fun saveFinalPresetAndFinish() {
        val usedIds = mutableSetOf<String>()
        val finalPlans = mutableListOf<FloorPlan>()

        for (fl in 1..earlyLast()) {
            earlyPlans[fl]?.let {
                finalPlans.add(it)
                usedIds.add(it.packId)
            }
        }

        var midFloor = 6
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

    internal fun updateStepHeader() {
        binding.tvWizardFloor.text = when {
            currentStep == STEP_OBSERVE ->
                "관측 (${observedIds.size} / ${packRepository.getObservation().maxSelect})"
            currentStep == STEP_SKILLS -> "스킬 갯수"
            currentStep <= earlyLast() -> "${currentStep}층"
            currentStep == STEP_MID_POOL -> "평행중첩"
            else -> "익스트림"
        }
    }

    internal fun loadStep(step: Int) {
        currentStep = step
        updateStepHeader()

        if (currentStep == STEP_OBSERVE) {
            binding.btnWizardPrev.visibility = View.VISIBLE
            binding.btnWizardNext.text = "다음 층"
            renderObservation()
            binding.scrollPackList.post { binding.scrollPackList.scrollTo(0, 0) }
            return
        }
        if (currentStep == STEP_SKILLS) {
            binding.btnWizardPrev.visibility = View.GONE
            binding.btnWizardNext.text = "다음"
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

    internal fun getAvailablePacksForCurrentStep(): List<PackData> {
        val all = packRepository.getAllPacks().filterNot { it.hidden }
        return when {
            currentStep <= earlyLast() -> {
                val excluded = (1 until currentStep).mapNotNull { earlyPlans[it]?.packId }.toSet()
                all.filter { floorsOf(it).contains(currentStep) && it.packId !in excluded }
            }
            currentStep == STEP_MID_POOL -> {
                val excluded = (1..earlyLast()).mapNotNull { earlyPlans[it]?.packId }.toSet()
                all.filter { pack -> floorsOf(pack).any { it in 6..10 } && pack.packId !in excluded }
            }
            else -> {
                val excluded = (1..earlyLast()).mapNotNull { earlyPlans[it]?.packId }.toSet() + midSelections.keys
                all.filter { pack -> floorsOf(pack).any { it in 11..15 } && pack.packId !in excluded }
            }
        }
    }

    internal fun computeGridColumns(gapPx: Int): Int {
        val containerW = binding.layoutPackList.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - dp(56))
        val targetCellPx = dp(TARGET_CARD_WIDTH_DP)
        return ((containerW + gapPx) / (targetCellPx + gapPx)).coerceAtLeast(MIN_GRID_COLUMNS)
    }

    internal fun resolveChapterSection(pack: PackData): String =
        PackChapters.chapterOf(pack.packName)

    internal fun appendPackRows(container: LinearLayout, packs: List<PackData>, gen: Int, gap: Int, cols: Int) {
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

    internal fun renderPackGrid() {
        renderGeneration++
        val gen = renderGeneration
        val container = binding.layoutPackList
        container.removeAllViews()
        currentPackCards.clear()

        val floorPacks = getAvailablePacksForCurrentStep()
        val gap = if (!isNormal && currentStep == STEP_EXTREME_POOL) dp(9) else dp(7)
        val cols = computeGridColumns(gap)

        val sections: List<Pair<String, List<PackData>>> = if (!isNormal && currentStep == STEP_EXTREME_POOL) {
            // 11~15층은 제목 없이 한 줄로 늘어놓는다. 순서는 다른 층과 같은 장 순서.
            val order = PackChapters.ORDER.withIndex().associate { (i, t) -> t to i }
            listOf("" to floorPacks.sortedBy { order[resolveChapterSection(it)] ?: Int.MAX_VALUE })
        } else {
            val grouped = floorPacks.groupBy { resolveChapterSection(it) }
            PackChapters.ORDER.map { title -> title to grouped[title].orEmpty() }
        }

        var renderedSections = 0
        for ((sectionTitle, sectionPacks) in sections) {
            if (sectionPacks.isEmpty()) continue

            if (sectionTitle.isNotEmpty()) {
                addSectionHeader(container, sectionTitle, first = renderedSections == 0)
                renderedSections++
            }

            appendPackRows(container, sectionPacks, gen, gap, cols)
        }
    }

    /** 팩 목록의 챕터 제목 줄. 관측 기프트의 등급 제목에도 쓴다. */
    internal fun addSectionHeader(container: LinearLayout, title: String, first: Boolean) {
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

    internal fun createPackCard(pack: PackData, gen: Int): LinearLayout {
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
            textSize = 12f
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
            textSize = 12f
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
    internal fun collectAllSelectedGiftIds(excludePackId: String? = null): Set<String> {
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
    internal fun syncSharedGiftAcrossSelectedPacks(giftId: String, isSelected: Boolean, sourcePackId: String?) {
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

    internal fun onPackCardClicked(pack: PackData) {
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
                    label = "6~10층",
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

    internal fun ensurePackCardVisible(packId: String) {
        val cardView = currentPackCards.firstOrNull { it.packId == packId }?.cardView ?: return
        ensureViewVisible(cardView)
    }

    /**
     * 고른 칸이 목록 안에서 다 보이도록 스크롤한다. 아래 띠가 새로 나타나 목록이
     * 줄어드는 경우도 있으므로 레이아웃이 끝난 뒤에 잰다.
     */
    internal fun ensureViewVisible(cardView: View) {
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

    internal fun handleMultiPoolClick(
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
            val restored = removedPoolGifts.remove(pack.packId).orEmpty().intersect(packGiftIds)
            poolMap[pack.packId] = (inherited + restored).toMutableSet()
            setFocused(pack.packId)
        } else if (getFocused() != pack.packId && pack.gifts.isNotEmpty()) {
            setFocused(pack.packId)
        } else {
            poolMap.remove(pack.packId)?.let { removedPoolGifts[pack.packId] = it.toSet() }
            setFocused(poolMap.keys.lastOrNull())
        }
        updateStepHeader()
    }

    internal fun buildPackFallbackArt(pack: PackData): View {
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
            textSize = 15f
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

    internal fun refreshPackSelectionVisuals() {
        for (refs in currentPackCards) {
            updateCardSelectionVisual(refs)
        }
    }

    internal fun updateCardSelectionVisual(refs: PackCardRefs) {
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
            // 고른 순서가 곧 층이다(저장할 때 이 순서로 5층, 6층… 을 붙인다).
            // 그 층에 나올 수 없는 팩이면 회색으로 표시한다.
            val pool = if (currentStep == STEP_MID_POOL) midSelections else extremeSelections
            val floor = (if (currentStep == STEP_MID_POOL) 6 else 11) + pool.keys.indexOf(refs.packId)
            val packFloors = packRepository.getPackById(refs.packId)?.let { floorsOf(it) }.orEmpty()
            val fits = packFloors.isEmpty() || floor in packFloors
            refs.badgeView.visibility = View.VISIBLE
            refs.badgeView.text = if (giftCount > 0) "${floor}층 · $giftCount" else "${floor}층"
            refs.badgeView.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (fits) "#CC8A1C21" else "#CC3A3A3A"))
                setStroke(dp(1), Color.parseColor(if (fits) "#F0C878" else "#8C8C8C"))
                cornerRadius = dp(4).toFloat()
            }
            refs.badgeView.paintFlags = if (fits) {
                refs.badgeView.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
            } else {
                refs.badgeView.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            }
        } else {
            refs.badgeView.visibility = View.GONE
        }
    }

    internal fun currentFocusedPackId(): String? = when {
        currentStep <= earlyLast() -> selectedEarlyPackId
        currentStep == STEP_MID_POOL -> focusedMidPackId
        else -> focusedExtremePackId
    }

    internal fun renderGiftIcons() {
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
            KeywordMark.attach(cell, packRepository.keywordOf(gift))
            TierMark.attach(cell, packRepository.tierOf(gift))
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

    internal class ObserveCellRefs(
        val giftId: String,
        val cell: View,
        val bg: ChamferFillDrawable,
        val star: ImageView
    )

    internal val observeCells = mutableListOf<ObserveCellRefs>()
    internal val observeTabs = mutableListOf<Pair<String, TextView>>()

    internal fun titleTypeface(): Typeface =
        runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
}
