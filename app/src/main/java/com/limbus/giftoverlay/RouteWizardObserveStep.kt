package com.limbus.giftoverlay

import com.limbus.giftoverlay.records.KeywordMark
import com.limbus.giftoverlay.records.TierMark
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.RouteWizardActivity.Companion.STEP_OBSERVE
import com.limbus.giftoverlay.RouteWizardActivity.ObserveCellRefs
import com.limbus.giftoverlay.RouteWizardActivity.PortraitCardFrame
import com.limbus.giftoverlay.model.ObservationGift
import com.limbus.giftoverlay.records.ChamferFillDrawable
import com.limbus.giftoverlay.records.IdentityFrameDrawable
import com.limbus.giftoverlay.util.LimbusButtonEffects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 루트 만들기: 판 시작 관측 기프트 단계 (최대 3개)

/**
 * 게임 관측창과 같은 키워드 묶음을 탭으로 두고, 고른 묶음의 기프트를 격자로 깐다.
 * 고른 기프트는 아래 띠에 모인다. 띠의 기프트를 누르면 뺀다.
 */
internal fun RouteWizardActivity.renderObservation() {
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
                textSize = 12f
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

internal fun RouteWizardActivity.paintObserveTabs() {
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

internal fun RouteWizardActivity.createObserveCell(gift: ObservationGift, gen: Int): View {
    val picked = gift.id in observedIds
    // 테두리는 기록 화면의 인격 그림과 같은 모따기 금테. 바닥 색은 giftCellFill.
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
    KeywordMark.attach(frame, packRepository.keywordOf(gift.asGiftData()))
    TierMark.attach(frame, packRepository.tierOf(gift.asGiftData()))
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

internal fun RouteWizardActivity.paintObserveCell(refs: ObserveCellRefs, picked: Boolean) {
    refs.bg.setColor(giftCellFill(picked))
    refs.star.visibility = if (picked) View.VISIBLE else View.GONE
}

internal fun RouteWizardActivity.toggleObserved(giftId: String, refs: ObserveCellRefs?) {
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
internal fun RouteWizardActivity.renderObservedStrip() {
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
            textSize = 12f
            typeface = runCatching { ResourcesCompat.getFont(this@renderObservedStrip, R.font.limbus_title) }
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
        KeywordMark.attach(cell, packRepository.keywordOf(gift.asGiftData()))
        TierMark.attach(cell, packRepository.tierOf(gift.asGiftData()))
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

/**
 * 기프트 칸 바닥. 검은 그림(녹슨 시계침, 벼락가지…)이 어두운 판에 묻혀 갈색을 깐다.
 * 아이콘 전체를 재 보면 절반 넘게 묻히는 것이 232개에서 4개로 준다. 고른 칸은 더 밝은
 * 황금빛이다. 빨강은 빨간 기프트가 묻혀서 쓰지 않는다.
 */
internal fun RouteWizardActivity.giftCellFill(picked: Boolean): Int =
    Color.parseColor(if (picked) "#966E2D" else "#4A3525")

/**
 * 누르는 불꽃과 인격 그림 금테를 함께 씌운다. 불꽃 효과가 foreground 를
 * 차지하므로 그 위에 금테를 겹친다. 불꽃이 테두리 안쪽에서 번지고 금테는 위에 남는다.
 */
internal fun RouteWizardActivity.attachFlameWithIdentityFrame(view: View, fillCorners: Boolean = false) {
    LimbusButtonEffects.attachFlameEffectToView(view, dp(4).toFloat())
    val frame = IdentityFrameDrawable(resources.displayMetrics.density, fillCorners = fillCorners)
    view.foreground = view.foreground?.let { LayerDrawable(arrayOf(it, frame)) } ?: frame
}

/** 기기에 없으면 저장소에서 받아 온다. 새 시즌 기프트도 앱 업데이트 없이 보인다. */
internal fun RouteWizardActivity.loadObserveIcon(gift: ObservationGift, onLoaded: (android.graphics.Bitmap) -> Unit) {
    val data = gift.asGiftData()
    // 한 묶음에 80개 넘게 깔리므로 풀기는 모두 IO 에서 한다.
    uiScope.launch {
        val bmp = withContext(Dispatchers.IO) { packRepository.loadGiftIconRemoteOrCache(data) }
        if (bmp != null) onLoaded(bmp)
    }
}

// ───────────────────────── 수감자별 스킬 갯수 ─────────────────────────
