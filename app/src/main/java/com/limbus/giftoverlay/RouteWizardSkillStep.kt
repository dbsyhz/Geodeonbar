package com.limbus.giftoverlay

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.limbus.giftoverlay.RouteWizardActivity.Companion.OFF_PORTRAIT_FILTER
import com.limbus.giftoverlay.RouteWizardActivity.Companion.SINNER_IMAGES
import com.limbus.giftoverlay.RouteWizardActivity.PortraitCardFrame
import com.limbus.giftoverlay.model.Sinners
import com.limbus.giftoverlay.util.SkillDialView

// 루트 만들기: 수감자별 1·2·3스킬 목표 갯수 단계

/**
 * 수감자를 번호 순서로 한 줄에 4명씩 세 줄로 깔고,
 * 수감자 칸 아래에 1·2·3스킬 다이얼을 나란히 둔다.
 * 수감자 칸을 누르면 켜고 끈다. 켜면 게임 기본값 3·2·1 로 시작한다.
 * 다이얼은 합이 6 이면 더 올라가지 않는다. 6 보다 작은 칸은 숫자가 붉어지고,
 * 그대로는 다음으로 넘어가지 않는다.
 */
internal fun RouteWizardActivity.renderSkillCounts() {
    renderGeneration++
    val container = binding.layoutPackList
    container.removeAllViews()
    currentPackCards.clear()
    binding.layoutGiftIcons.removeAllViews()
    binding.scrollGiftIcons.visibility = View.GONE

    // 한 줄에 4명씩 세 줄. 칸이 넓어 그림과 다이얼이 크게 보인다.
    val cols = 4
    val gap = dp(8)
    for (rowStart in 0 until Sinners.COUNT step cols) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(22) }
        }
        for (col in 0 until cols) {
            val cell = createSkillCell(rowStart + col)
            cell.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (col < cols - 1) marginEnd = gap
            }
            row.addView(cell)
        }
        container.addView(row)
    }
}

internal fun RouteWizardActivity.createSkillCell(sinner: Int): View {
    val density = resources.displayMetrics.density
    val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    // 수감자 칸. 기본 인격(LCB 수감자) 그림에 기록 화면 인격 그림과 같은 금테를 두른다.
    // 그림이 네모라 잘라낸 모서리는 패널 바닥색으로 메운다.
    val card = PortraitCardFrame(this, 1.25f).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        contentDescription = Sinners.NAMES[sinner]
    }
    val portrait = ImageView(this).apply {
        setImageResource(SINNER_IMAGES[sinner])
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }
    card.addView(portrait)
    attachFlameWithIdentityFrame(card, fillCorners = true)
    cell.addView(card)

    // 1·2·3 열 표시
    val labels = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) }
    }
    val dials = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(58)
        ).apply { topMargin = dp(1) }
    }
    val views = mutableListOf<SkillDialView>()

    fun paint() {
        val t = skillTargets[sinner]
        val on = t != null
        // 정하지 않은 수감자는 그림을 흑백으로 어둡게 둔다
        portrait.colorFilter = if (on) null else OFF_PORTRAIT_FILTER
        portrait.alpha = if (on) 1f else 0.55f
        val ok = t != null && t.sum() == Sinners.SKILL_TOTAL
        views.forEachIndexed { k, d ->
            d.active = on
            // 굴리는 중에는 다이얼이 이미 그 값이다. 다시 넣으면 밀린 거리가 풀린다.
            if (t != null && d.value != t[k]) d.setValue(t[k])
            d.valueColor = Color.parseColor(if (ok) "#FFF4CC" else "#FF6B5A")
        }
    }

    for (k in 0..2) {
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            if (k < 2) marginEnd = dp(1)
        }
        labels.addView(TextView(this).apply {
            text = "${k + 1}"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#C9A96E"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (k < 2) marginEnd = dp(1)
            }
        })
        val dial = SkillDialView(this).apply {
            layoutParams = lp
            typeface = titleTypeface()
            maxValue = Sinners.SKILL_TOTAL
            // 합이 6 이면 더 올라가지 않는다
            canChange = { from, to ->
                val t = skillTargets[sinner]
                t != null && (to < from || t.sum() < Sinners.SKILL_TOTAL)
            }
            onValueChanged = { v ->
                skillTargets[sinner]?.let { it[k] = v }
                paint()
            }
        }
        views += dial
        dials.addView(dial)
    }
    cell.addView(labels)
    cell.addView(dials)

    card.setOnClickListener {
        skillTargets[sinner] = if (skillTargets[sinner] == null) Sinners.DEFAULT_SKILLS.toIntArray() else null
        paint()
    }
    paint()
    return cell
}
