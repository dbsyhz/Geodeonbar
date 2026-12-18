package com.limbus.giftoverlay

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.button.MaterialButton
import com.limbus.giftoverlay.model.RunRecord
import com.limbus.giftoverlay.util.LimbusButtonEffects
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 시작 버튼을 눌렀을 때 새로하기 / 이어하기를 고르는 창.
 *
 * 이어할 수 있는 기록(클리어 화면을 안 봤고, 1층 지도를 봤고, 15층 전에 끝난 판)이
 * 하나도 없으면 창 없이 바로 새로하기다. 고르면 [onPick] 에 기록 id(새로하기는 null)를
 * 넘긴다. 창을 닫으면 아무것도 안 한다(캡처 허용 창도 안 뜬다).
 */
object ResumeRunPicker {

    private const val MAX_ROWS = 5

    fun candidates(records: List<RunRecord>): List<RunRecord> = records
        .filter { !it.cleared && it.mapSeen != false && (it.lastFloor() ?: 0) in 1..14 }
        .sortedByDescending { it.startedAtEpochMs }
        .take(MAX_ROWS)

    fun show(activity: Activity, records: List<RunRecord>, onPick: (String?) -> Unit) {
        val list = candidates(records)
        if (list.isEmpty()) {
            onPick(null)
            return
        }
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val titleFont = runCatching { ResourcesCompat.getFont(activity, R.font.limbus_title) }.getOrNull()
            ?: Typeface.DEFAULT

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_rivet_panel)
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        val title = TextView(activity).apply {
            textSize = 22.5f
            typeface = titleFont
            setTextColor(Color.parseColor("#F4DAA2"))
        }
        box.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(body)

        val dialog = AlertDialog.Builder(activity).setView(box).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        fun button(label: String, crimson: Boolean, onClick: () -> Unit) = MaterialButton(activity).apply {
            text = label
            textSize = 16f
            typeface = titleFont
            setTextColor(Color.parseColor(if (crimson) "#FFF6E5" else "#E6D2AE"))
            insetTop = 0
            insetBottom = 0
            backgroundTintList = null
            setBackgroundResource(if (crimson) R.drawable.bg_btn_primary else R.drawable.bg_btn_normal)
            setOnClickListener { onClick() }
        }.also { LimbusButtonEffects.attachFlameEffect(it) }

        // 두 화면이 서로를 부르므로 변수로 둔다
        var showChoice: () -> Unit = {}
        var showList: () -> Unit = {}

        showChoice = {
            title.text = "시작"
            body.removeAllViews()
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("새로하기", crimson = true) {
                dialog.dismiss()
                onPick(null)
            }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(12) })
            row.addView(button("이어하기", crimson = false) { showList() },
                LinearLayout.LayoutParams(0, dp(46), 1f))
            body.addView(row)
        }

        showList = {
            title.text = "이어하기"
            body.removeAllViews()
            val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA)
            for (rec in list) {
                val line = "${fmt.format(Date(rec.startedAtEpochMs))} · ${rec.lastFloor()}층 · " +
                    "${rec.routeName.ifBlank { rec.title }} · ${RunRecord.formatTotal(rec.elapsedMs)}"
                val b = button(line, crimson = false) {
                    dialog.dismiss()
                    onPick(rec.id)
                }.apply {
                    textSize = 13.5f
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setPadding(dp(14), 0, dp(14), 0)
                    isAllCaps = false
                    maxLines = 1
                }
                body.addView(b, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46)
                ).apply { bottomMargin = dp(8) })
            }
            body.addView(button("뒤로", crimson = false) { showChoice() },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(4) })
        }

        showChoice()
        dialog.show()
    }

}
