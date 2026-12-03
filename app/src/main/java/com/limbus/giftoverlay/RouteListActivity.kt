package com.limbus.giftoverlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.databinding.ActivityRouteListBinding
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.util.LimbusButtonEffects

class RouteListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRouteListBinding
    private lateinit var packRepository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private var pendingFileSlotIndex: Int = 0
    private var currentSelectedSlot: Int = 0
    private val rowContainers = mutableMapOf<Int, LinearLayout>()
    private val selectorViews = mutableMapOf<Int, ImageView>()

    private val exportFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val preset = routeRepository.getSlot(pendingFileSlotIndex)
        val ok = runCatching {
            contentResolver.openOutputStream(uri)?.use { os ->
                os.write(routeRepository.encodeJson(preset, packRepository).toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
        Toast.makeText(this, if (ok) "내보내기 완료" else "내보내기 실패", Toast.LENGTH_SHORT).show()
    }

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val raw = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, "가져오기 실패", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        applyImportedData(pendingFileSlotIndex, raw)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRouteListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        packRepository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        routeRepository = RoutePresetRepository(this)

        binding.btnCloseRouteList.setOnClickListener { finish() }
        LimbusButtonEffects.attachFlameEffect(binding.btnCloseRouteList)
        renderRows()
    }

    override fun onResume() {
        super.onResume()
        renderRows()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeRowBackground(isSelected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            setColor(if (isSelected) Color.parseColor("#CC311717") else Color.parseColor("#CC1B1513"))
            setStroke(
                dp(1),
                if (isSelected) Color.parseColor("#E6C07B") else Color.parseColor("#668C6B3B")
            )
            cornerRadius = dp(4).toFloat()
        }

    private fun selectSlotWithAnimation(newSlotIndex: Int) {
        val prevSlotIndex = currentSelectedSlot
        if (prevSlotIndex == newSlotIndex) {
            // 이미 선택된 슬롯을 다시 누르면 단테 시계 틱톡 반응 애니메이션
            selectorViews[newSlotIndex]?.let { iv ->
                iv.animate().cancel()
                iv.scaleX = 0.88f
                iv.scaleY = 0.88f
                iv.rotation = -20f
                iv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .rotation(0f)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(2.0f))
                    .start()
            }
            return
        }

        currentSelectedSlot = newSlotIndex
        routeRepository.setSelectedSlotIndex(newSlotIndex)

        // 이전 슬롯: 빈 황동 원으로 부드럽게 복귀
        rowContainers[prevSlotIndex]?.background = makeRowBackground(false)
        selectorViews[prevSlotIndex]?.let { prevIv ->
            prevIv.animate().cancel()
            prevIv.setImageResource(R.drawable.bg_slot_circle_idle)
            prevIv.scaleX = 0.82f
            prevIv.scaleY = 0.82f
            prevIv.rotation = 25f
            prevIv.animate()
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .setDuration(200L)
                .start()
        }

        // 새 선택 슬롯: 단테 시계 머리로 회전+탄성 팝 애니메이션
        rowContainers[newSlotIndex]?.background = makeRowBackground(true)
        selectorViews[newSlotIndex]?.let { newIv ->
            newIv.animate().cancel()
            newIv.setImageResource(R.drawable.ic_dante_clock)
            newIv.scaleX = 0.42f
            newIv.scaleY = 0.42f
            newIv.rotation = -60f
            newIv.alpha = 0.55f
            newIv.animate()
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .alpha(1f)
                .setDuration(300L)
                .setInterpolator(OvershootInterpolator(2.2f))
                .start()
        }
    }

    private fun renderRows() {
        val store = routeRepository.loadStore()
        currentSelectedSlot = store.selectedSlotIndex
        rowContainers.clear()
        selectorViews.clear()

        val container = binding.layoutRouteRows
        container.removeAllViews()

        val circleSize = dp(24)

        for (slot in store.slots) {
            val isSelected = slot.slotIndex == store.selectedSlotIndex
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                layoutParams = lp
                setPadding(dp(10), dp(10), dp(8), dp(10))
                background = makeRowBackground(isSelected)
            }
            rowContainers[slot.slotIndex] = row

            // 행 전체(버튼 외 영역) 터치 시 해당 루트 선택 + 단테 시계 애니메이션
            row.setOnClickListener {
                selectSlotWithAnimation(slot.slotIndex)
            }

            // 좌측: 24dp 원형 선택 아이콘 (선택 시 단테 시계 머리 + 회전/탄성 애니메이션)
            val selectIcon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(circleSize, circleSize).apply {
                    marginEnd = dp(9)
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(if (isSelected) R.drawable.ic_dante_clock else R.drawable.bg_slot_circle_idle)
                setOnClickListener {
                    selectSlotWithAnimation(slot.slotIndex)
                }
            }
            selectorViews[slot.slotIndex] = selectIcon
            row.addView(selectIcon)

            // 중앙: 루트 이름 & 팩 개수 (터치 시 해당 루트 선택)
            val displayName = slot.name.ifBlank { "슬롯 ${slot.slotIndex + 1}" }
            val middle = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectSlotWithAnimation(slot.slotIndex)
                }
            }
            val tvTitle = TextView(this).apply {
                text = "${slot.slotIndex + 1}. $displayName"
                textSize = 13.5f
                setTextColor(Color.parseColor("#F4E3C2"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val tvMeta = TextView(this).apply {
                text = if (slot.floors.isNotEmpty()) "${slot.floors.size}팩" else "-"
                textSize = 11f
                setTextColor(Color.parseColor("#A68E68"))
            }
            middle.addView(tvTitle)
            middle.addView(tvMeta)
            row.addView(middle)

            // 우측: 수정(크림슨) / 가져오기(슬레이트 블루) / 내보내기(앤티크 브론즈) 3종 컬러 구분 버튼
            val btnEdit = makeMiniButton(
                label = "수정",
                bgHex = "#6E1A20",
                strokeHex = "#D9A052",
                textHex = "#FFF3DC"
            ) {
                selectSlotWithAnimation(slot.slotIndex)
                showSlotSetupDialog(slot)
            }
            val btnImport = makeMiniButton(
                label = "가져오기",
                bgHex = "#1B3147",
                strokeHex = "#5C95C4",
                textHex = "#DCF0FF"
            ) {
                showImportDialog(slot.slotIndex)
            }
            val btnExport = makeMiniButton(
                label = "내보내기",
                bgHex = "#2F2614",
                strokeHex = "#C29B44",
                textHex = "#F7E2A8"
            ) {
                showExportDialog(slot)
            }
            (btnEdit.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(4)
            (btnImport.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(4)
            row.addView(btnEdit)
            row.addView(btnImport)
            row.addView(btnExport)

            container.addView(row)
        }
    }

    private fun makeMiniButton(
        label: String,
        bgHex: String,
        strokeHex: String,
        textHex: String,
        onClick: () -> Unit
    ): MaterialButton {
        return MaterialButton(this).apply {
            text = label
            textSize = 10.5f
            setTextColor(Color.parseColor(textHex))
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(32)
            minimumHeight = dp(32)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(7), 0, dp(7), 0)
            cornerRadius = dp(4)
            setBackgroundColor(Color.parseColor(bgHex))
            strokeWidth = dp(1)
            strokeColor = android.content.res.ColorStateList.valueOf(Color.parseColor(strokeHex))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
            )
            setOnClickListener { onClick() }
            LimbusButtonEffects.attachFlameEffect(this)
        }
    }

    private fun showSlotSetupDialog(slot: RoutePreset) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#181311"))
                setStroke(dp(1), Color.parseColor("#A68246"))
                cornerRadius = dp(5).toFloat()
            }
        }

        val etName = EditText(this).apply {
            hint = "이름"
            setHintTextColor(Color.parseColor("#7D6B52"))
            setText(slot.name.ifBlank { "루트 ${slot.slotIndex + 1}" })
            setTextColor(Color.parseColor("#F4E3C2"))
            textSize = 15f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E0B0A"))
                setStroke(dp(1), Color.parseColor("#8C6B3B"))
                cornerRadius = dp(4).toFloat()
            }
        }
        box.addView(etName)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14)
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setView(box)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val btnCancel = MaterialButton(this).apply {
            text = "취소"
            textSize = 13.5f
            setTextColor(Color.parseColor("#D8C29F"))
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(4)
            setBackgroundColor(Color.parseColor("#1B1412"))
            strokeWidth = dp(1)
            strokeColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#6E5431"))
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { dialog.dismiss() }
        }

        val btnConfirm = MaterialButton(this).apply {
            text = "다음"
            textSize = 13.5f
            setTextColor(Color.parseColor("#FFF6E5"))
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(4)
            setBackgroundColor(Color.parseColor("#8A1C21"))
            strokeWidth = dp(1)
            strokeColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#D9AD62"))
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            setOnClickListener {
                val chosenName = etName.text?.toString()?.trim().orEmpty().ifBlank { "루트 ${slot.slotIndex + 1}" }
                dialog.dismiss()
                val intent = Intent(this@RouteListActivity, RouteWizardActivity::class.java).apply {
                    putExtra(RouteWizardActivity.EXTRA_SLOT_INDEX, slot.slotIndex)
                    putExtra(RouteWizardActivity.EXTRA_ROUTE_NAME, chosenName)
                    putExtra(RouteWizardActivity.EXTRA_MAX_FLOOR, 15)
                }
                startActivity(intent)
            }
        }
        LimbusButtonEffects.attachFlameEffect(btnCancel)
        LimbusButtonEffects.attachFlameEffect(btnConfirm)
        btnRow.addView(btnCancel)
        btnRow.addView(btnConfirm)
        box.addView(btnRow)
        dialog.show()
    }

    private fun showExportDialog(slot: RoutePreset) {
        if (slot.floors.isEmpty()) {
            Toast.makeText(this, "비어 있는 슬롯입니다.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("내보내기")
            .setItems(arrayOf("공유코드 복사", "파일로 저장")) { _, which ->
                if (which == 0) {
                    val code = routeRepository.encodeShareCode(slot, packRepository)
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("geodeonbar_route", code))
                    Toast.makeText(this, "공유코드 복사 완료", Toast.LENGTH_SHORT).show()
                } else {
                    pendingFileSlotIndex = slot.slotIndex
                    val safeName = slot.name.replace(Regex("[^A-Za-z0-9가-힣._-]"), "_").ifBlank { "route_${slot.slotIndex + 1}" }
                    exportFileLauncher.launch("$safeName.json")
                }
            }
            .show()
    }

    private fun showImportDialog(slotIndex: Int) {
        AlertDialog.Builder(this)
            .setTitle("가져오기")
            .setItems(arrayOf("공유코드 붙여넣기", "파일 불러오기")) { _, which ->
                if (which == 0) {
                    val et = EditText(this).apply {
                        hint = "GDB1:..."
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                    }
                    AlertDialog.Builder(this)
                        .setTitle("공유코드 입력")
                        .setView(et)
                        .setPositiveButton("적용") { _, _ ->
                            applyImportedData(slotIndex, et.text?.toString().orEmpty())
                        }
                        .setNegativeButton("취소", null)
                        .show()
                } else {
                    pendingFileSlotIndex = slotIndex
                    importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            .show()
    }

    private fun applyImportedData(slotIndex: Int, raw: String) {
        val res = routeRepository.decodeShareCode(raw, packRepository)
        val decoded = res.preset
        if (decoded == null) {
            val msg = res.error?.userMessage ?: "올바르지 않은 코드입니다."
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        val finalName = decoded.name.ifBlank { "루트 ${slotIndex + 1}" }
        routeRepository.saveSlot(slotIndex, decoded.copy(slotIndex = slotIndex, name = finalName))
        routeRepository.setSelectedSlotIndex(slotIndex)
        renderRows()
        Toast.makeText(this, "가져오기 완료", Toast.LENGTH_SHORT).show()
    }
}
