package com.limbus.giftoverlay

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.databinding.ActivityRouteListBinding
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.util.LimbusButtonEffects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections

class RouteListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRouteListBinding
    private lateinit var packRepository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private lateinit var adapter: RouteSlotAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var pendingFileSlotIndex: Int = 0
    private var currentSelectedSlot: Int = 0
    private var summaryGeneration: Int = 0
    private val slotItems = mutableListOf<RoutePreset>()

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
            contentResolver.openInputStream(uri)?.use { input ->
                val maxBytes = 65_536
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) return@use null
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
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

        setupRecyclerView()
        setupBottomActions()
        LimbusButtonEffects.applyToAllButtons(binding.root)
        reloadSlots()
    }

    override fun onResume() {
        super.onResume()
        reloadSlots()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setupBottomActions() {
        binding.btnCloseRouteList.setOnClickListener { finish() }

        binding.btnEditRoute.setOnClickListener {
            val slot = slotItems.getOrNull(currentSelectedSlot) ?: return@setOnClickListener
            showSlotSetupDialog(slot)
        }

        binding.btnImportRoute.setOnClickListener {
            showImportDialog(currentSelectedSlot)
        }

        binding.btnExportRoute.setOnClickListener {
            val slot = slotItems.getOrNull(currentSelectedSlot) ?: return@setOnClickListener
            showExportDialog(slot)
        }

        binding.btnResetRoute.setOnClickListener {
            val slot = slotItems.getOrNull(currentSelectedSlot) ?: return@setOnClickListener
            val hasData = slot.name.isNotBlank() || slot.floors.isNotEmpty()
            if (!hasData) {
                Toast.makeText(this, "이미 비어 있는 루트입니다.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val displayName = slot.name.ifBlank { "슬롯 ${slot.slotIndex + 1}" }
            showResetConfirmDialog(slot, displayName)
        }
    }

    private fun setupRecyclerView() {
        adapter = RouteSlotAdapter()
        binding.rvRouteList.layoutManager = LinearLayoutManager(this)
        binding.rvRouteList.adapter = adapter

        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = true

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false

                Collections.swap(slotItems, from, to)
                currentSelectedSlot = when (currentSelectedSlot) {
                    from -> to
                    to -> from
                    else -> currentSelectedSlot
                }
                adapter.notifyItemMoved(from, to)
                recyclerView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    viewHolder.itemView.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120L).start()
                    viewHolder.itemView.elevation = dp(8).toFloat()
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                viewHolder.itemView.elevation = 0f
                // 드래그 종료 시 새 순서를 영구 저장
                val normalized = slotItems.mapIndexed { idx, preset -> preset.copy(slotIndex = idx) }
                slotItems.clear()
                slotItems.addAll(normalized)
                routeRepository.saveReorderedSlots(slotItems, currentSelectedSlot)
                renderSummaryCard()
            }
        }

        itemTouchHelper = ItemTouchHelper(callback)
        itemTouchHelper.attachToRecyclerView(binding.rvRouteList)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun reloadSlots() {
        val store = routeRepository.loadStore()
        currentSelectedSlot = store.selectedSlotIndex
        slotItems.clear()
        slotItems.addAll(store.slots)
        adapter.notifyDataSetChanged()
        renderSummaryCard()
    }

    private fun makeRowBackground(isSelected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            setColor(if (isSelected) Color.parseColor("#CC311717") else Color.parseColor("#CC1B1513"))
            setStroke(
                dp(1),
                if (isSelected) Color.parseColor("#E6C07B") else Color.parseColor("#558C6B3B")
            )
            cornerRadius = dp(5).toFloat()
        }

    private fun renderSummaryCard() {
        summaryGeneration++
        val gen = summaryGeneration
        val slot = slotItems.getOrNull(currentSelectedSlot) ?: RoutePreset(slotIndex = currentSelectedSlot)
        val displayName = slot.name.ifBlank { "슬롯 ${slot.slotIndex + 1}" }
        val packCount = slot.floors.size

        binding.tvSummaryTitle.text = displayName
        // 팩 수는 아래 슬롯 줄에도, 팩 그림 수로도 이미 보인다. 제목 옆에서
        // 자리만 차지해 긴 이름이 잘렸다.
        binding.btnEditRoute.text = if (packCount > 0) "수정" else "루트 설정"

        // 빈 슬롯이면 내보내기 버튼 흐리게 표시
        val hasData = slot.name.isNotBlank() || packCount > 0
        binding.btnExportRoute.alpha = if (packCount > 0) 1.0f else 0.45f
        binding.btnResetRoute.alpha = if (hasData) 1.0f else 0.4f

        val thumbsContainer = binding.layoutSummaryThumbs
        thumbsContainer.removeAllViews()

        // 예전에는 다섯 칸만 보여 주고 나머지를 버렸다. 루트는 5·10·15 층까지
        // 가므로 열다섯 개가 다 보여야 한다. 한 줄에 다 넣으면 칸이 너무
        // 작아지니 최대 두 줄로 나누고, 그 줄에 맞는 가장 큰 칸을 쓴다.
        val previewPlans = slot.floors.sortedBy { it.floor }
        if (previewPlans.isEmpty()) {
            val emptyTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(72)
                )
                gravity = Gravity.CENTER
                text = "하단 '루트 설정' 또는 가져오기로 프리셋을 구성해 보세요"
                textSize = 16f
                setTextColor(Color.parseColor("#8F7B5E"))
            }
            thumbsContainer.addView(emptyTv)
            return
        }

        val rowCount = if (previewPlans.size <= 5) 1 else 2
        val colCount = ((previewPlans.size + rowCount - 1) / rowCount).coerceAtLeast(1)
        val gap = dp(6)
        // 바깥 여백 14 + 바깥 패딩 12 + 카드 패딩 12, 양쪽
        val sideInset = dp(14 + 12 + 12) * 2
        val available = (resources.displayMetrics.widthPixels - sideInset).coerceAtLeast(dp(120))
        val thumbW = ((available - gap * (colCount - 1)) / colCount).coerceAtMost(dp(54))
        val thumbH = thumbW * 4 / 3
        val withSuffix = thumbW >= dp(46)
        val badgeSize = (13f * thumbW / dp(54).toFloat()).coerceAtLeast(9f)

        var row: LinearLayout? = null
        for ((idx, fp) in previewPlans.withIndex()) {
            if (idx % colCount == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { if (idx > 0) it.topMargin = gap }
                }
                thumbsContainer.addView(row)
            }
            val pack = packRepository.getPackById(fp.packId) ?: continue
            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
                    if (idx % colCount > 0) marginStart = gap
                }
                clipToOutline = true
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#241B17"))
                    setStroke(dp(1), Color.parseColor("#9A7B47"))
                    cornerRadius = dp(4).toFloat()
                }
            }

            val iv = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            cell.addView(iv)

            val floorBadge = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply {
                    setMargins(dp(2), dp(2), 0, 0)
                }
                // 예전에는 5층 이상을 전부 '5+' 로 적어 몇 층인지 알 수 없었다.
                text = if (withSuffix) "${fp.floor}F" else "${fp.floor}"
                textSize = badgeSize
                setTypeface(null, Typeface.NORMAL)
                setTextColor(Color.parseColor("#FFF3DC"))
                setPadding(dp(3), dp(1), dp(3), dp(1))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#CC140E0C"))
                    cornerRadius = dp(3).toFloat()
                }
            }
            cell.addView(floorBadge)

            val cached = packRepository.loadPackImage(pack)
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else {
                uiScope.launch {
                    val remote = withContext(Dispatchers.IO) { packRepository.loadPackImageRemoteOrCache(pack) }
                    if (gen == summaryGeneration && remote != null) {
                        iv.setImageBitmap(remote)
                    }
                }
            }

            row?.addView(cell)
        }
    }

    private inner class SlotViewHolder(
        val row: LinearLayout,
        val selectIcon: ImageView,
        val tvTitle: TextView,
        val tvMeta: TextView,
        val dragHandle: ImageView
    ) : RecyclerView.ViewHolder(row)

    private inner class RouteSlotAdapter : RecyclerView.Adapter<SlotViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SlotViewHolder {
            val circleSize = dp(24)

            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(7)
                }
                setPadding(dp(12), dp(11), dp(10), dp(11))
            }

            val selectIcon = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(circleSize, circleSize).apply {
                    marginEnd = dp(11)
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            row.addView(selectIcon)

            val middle = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val tvTitle = TextView(parent.context).apply {
                textSize = 19f
                typeface = runCatching { ResourcesCompat.getFont(parent.context, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tvMeta = TextView(parent.context).apply {
                textSize = 15.5f
                setTextColor(Color.parseColor("#A68E68"))
            }
            middle.addView(tvTitle)
            middle.addView(tvMeta)
            row.addView(middle)

            // 우측 끝: 볼드체 삼선(≡) 드래그 핸들
            val dragHandle = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                setPadding(dp(6), dp(6), dp(6), dp(6))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(R.drawable.ic_drag_handle)
                contentDescription = "순서 변경"
            }
            row.addView(dragHandle)

            return SlotViewHolder(row, selectIcon, tvTitle, tvMeta, dragHandle)
        }

        override fun getItemCount(): Int = slotItems.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: SlotViewHolder, position: Int) {
            val slot = slotItems[position]
            val isSelected = position == currentSelectedSlot
            val isEmpty = slot.floors.isEmpty()
            val displayName = slot.name.ifBlank { "슬롯 ${position + 1}" }

            holder.row.background = makeRowBackground(isSelected)
            holder.selectIcon.setImageResource(
                if (isSelected) R.drawable.ic_dante_clock else R.drawable.bg_slot_circle_idle
            )
            // 번호 제거: 루트 이름만 깔끔하게 표시
            holder.tvTitle.text = displayName
            holder.tvTitle.setTextColor(
                when {
                    isSelected -> Color.parseColor("#FFF3DC")
                    isEmpty -> Color.parseColor("#8F7F6A")
                    else -> Color.parseColor("#EEDBB8")
                }
            )
            holder.tvTitle.setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
            holder.tvMeta.text = if (!isEmpty) "${slot.floors.size}팩" else "-"
            holder.dragHandle.alpha = if (isSelected) 0.95f else 0.55f

            holder.row.setOnClickListener { v ->
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                selectSlot(pos, holder.selectIcon)
            }

            // 삼선 핸들을 터치해 움직이면 바로 드래그 시작 (행 전체 꾹 누르기도 ItemTouchHelper로 동시 지원)
            holder.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    itemTouchHelper.startDrag(holder)
                }
                false
            }
        }
    }

    private fun selectSlot(newPos: Int, clickedIcon: ImageView) {
        val prevPos = currentSelectedSlot
        if (prevPos == newPos) {
            clickedIcon.animate().cancel()
            clickedIcon.scaleX = 0.86f
            clickedIcon.scaleY = 0.86f
            clickedIcon.rotation = -20f
            clickedIcon.animate()
                .scaleX(1f)
                .scaleY(1f)
                .rotation(0f)
                .setDuration(220L)
                .setInterpolator(OvershootInterpolator(2.0f))
                .start()
            return
        }

        currentSelectedSlot = newPos
        routeRepository.setSelectedSlotIndex(newPos)
        adapter.notifyItemChanged(prevPos)
        adapter.notifyItemChanged(newPos)
        renderSummaryCard()

        binding.rvRouteList.post {
            val vh = binding.rvRouteList.findViewHolderForAdapterPosition(newPos) as? SlotViewHolder
            vh?.selectIcon?.let { iv ->
                iv.animate().cancel()
                iv.scaleX = 0.42f
                iv.scaleY = 0.42f
                iv.rotation = -60f
                iv.alpha = 0.55f
                iv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .rotation(0f)
                    .alpha(1f)
                    .setDuration(280L)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
            }
        }
    }

    private fun makeLimbusDialogBox(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_rivet_panel)
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
    }

    private fun makeLimbusDialogTitle(titleText: String): TextView {
        val titleFont = runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
        return TextView(this).apply {
            text = titleText
            textSize = 22.5f
            typeface = titleFont
            setTextColor(Color.parseColor("#F4DAA2"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
    }

    private fun makeLimbusDialogButton(label: String, isCrimson: Boolean, onClick: () -> Unit): MaterialButton {
        val titleFont = runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
        return MaterialButton(this).apply {
            text = label
            textSize = 18f
            typeface = titleFont
            setTextColor(Color.parseColor(if (isCrimson) "#FFF6E5" else "#E6D2AE"))
            insetTop = 0
            insetBottom = 0
            backgroundTintList = null
            setBackgroundResource(if (isCrimson) R.drawable.bg_btn_primary else R.drawable.bg_btn_normal)
            setOnClickListener { onClick() }
        }.also { LimbusButtonEffects.attachFlameEffect(it) }
    }

    private fun showLimbusDialog(box: LinearLayout): AlertDialog {
        val dialog = AlertDialog.Builder(this)
            .setView(box)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        return dialog
    }

    private fun showResetConfirmDialog(slot: RoutePreset, displayName: String) {
        val box = makeLimbusDialogBox()
        box.addView(makeLimbusDialogTitle("루트 초기화"))

        val msgTv = TextView(this).apply {
            text = "'$displayName' 루트를 초기화할까요?\n저장된 층별 테마팩과 에고기프트 설정이 모두 지워집니다."
            textSize = 17f
            setTextColor(Color.parseColor("#D8C6A8"))
            setLineSpacing(dp(3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        box.addView(msgTv)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(18)
            }
        }
        lateinit var dialog: AlertDialog
        val btnCancel = makeLimbusDialogButton("취소", isCrimson = false) { dialog.dismiss() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(12) }
        }
        val btnConfirm = makeLimbusDialogButton("초기화", isCrimson = true) {
            dialog.dismiss()
            routeRepository.saveSlot(
                slot.slotIndex,
                RoutePreset(
                    slotIndex = slot.slotIndex,
                    name = "",
                    maxFloor = 15,
                    floors = emptyList()
                )
            )
            reloadSlots()
            Toast.makeText(this, "'$displayName' 루트를 초기화했습니다.", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnConfirm)
        box.addView(btnRow)
        dialog = showLimbusDialog(box)
    }

    private fun showSlotSetupDialog(slot: RoutePreset) {
        val box = makeLimbusDialogBox()
        box.addView(makeLimbusDialogTitle("루트 이름"))

        val etName = EditText(this).apply {
            hint = "이름"
            setHintTextColor(Color.parseColor("#7D6B52"))
            setText(slot.name.ifBlank { "루트 ${slot.slotIndex + 1}" })
            setTextColor(Color.parseColor("#F4E3C2"))
            textSize = 20f
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E0B0A"))
                setStroke(dp(1), Color.parseColor("#8C6B3B"))
                cornerRadius = dp(4).toFloat()
            }
        }
        box.addView(etName)

        // 난이도는 층마다 나오는 팩을 바꾸므로 루트를 짜기 전에 정해야 한다.
        var isNormal = slot.difficulty == "normal"
        val diffRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val tabNormal = makeDifficultyTab("노말")
        val tabHard = makeDifficultyTab("하드")
        fun paintTabs() {
            styleDifficultyTab(tabNormal, isNormal)
            styleDifficultyTab(tabHard, !isNormal)
        }
        tabNormal.layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            .apply { marginEnd = dp(10) }
        tabHard.layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
        tabNormal.setOnClickListener { if (!isNormal) { isNormal = true; paintTabs() } }
        tabHard.setOnClickListener { if (isNormal) { isNormal = false; paintTabs() } }
        paintTabs()
        diffRow.addView(tabNormal)
        diffRow.addView(tabHard)
        box.addView(diffRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
            }
        }

        lateinit var dialog: AlertDialog
        val btnCancel = makeLimbusDialogButton("취소", isCrimson = false) { dialog.dismiss() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(12) }
        }
        val btnConfirm = makeLimbusDialogButton("다음", isCrimson = true) {
            val chosenName = etName.text?.toString()?.trim().orEmpty().ifBlank { "루트 ${slot.slotIndex + 1}" }
            dialog.dismiss()
            val intent = Intent(this@RouteListActivity, RouteWizardActivity::class.java).apply {
                putExtra(RouteWizardActivity.EXTRA_SLOT_INDEX, slot.slotIndex)
                putExtra(RouteWizardActivity.EXTRA_ROUTE_NAME, chosenName)
                putExtra(RouteWizardActivity.EXTRA_DIFFICULTY, if (isNormal) "normal" else "hard")
            }
            startActivity(intent)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnConfirm)
        box.addView(btnRow)
        dialog = showLimbusDialog(box)
    }

    /** 노말·하드 전환 탭. 팩 카드와 같은 색과 같은 누름 효과를 쓴다. */
    private fun makeDifficultyTab(label: String): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 16f
        LimbusButtonEffects.attachFlameEffectToView(this, dp(6).toFloat())
    }

    private fun styleDifficultyTab(view: TextView, on: Boolean) {
        view.background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(Color.parseColor(if (on) "#CC8A1C21" else "#33000000"))
            setStroke(dp(if (on) 2 else 1), Color.parseColor(if (on) "#FFD97D" else "#558C6B3B"))
        }
        view.setTextColor(Color.parseColor(if (on) "#F4DAA2" else "#8E7A55"))
        view.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun showExportDialog(slot: RoutePreset) {
        if (slot.floors.isEmpty()) {
            Toast.makeText(this, "비어 있는 슬롯입니다.", Toast.LENGTH_SHORT).show()
            return
        }
        val box = makeLimbusDialogBox()
        box.addView(makeLimbusDialogTitle("내보내기"))

        lateinit var dialog: AlertDialog
        val btnCopy = makeLimbusDialogButton("공유코드 복사", isCrimson = true) {
            dialog.dismiss()
            val code = routeRepository.encodeShareCode(slot, packRepository)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("geodeonbar_route", code))
            Toast.makeText(this, "공유코드 복사 완료", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                bottomMargin = dp(10)
            }
        }
        val btnPc = makeLimbusDialogButton("공유코드 복사(PC)", isCrimson = false) {
            dialog.dismiss()
            val code = routeRepository.encodePcShareCode(slot, packRepository)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("geodeonbar_route", code))
            Toast.makeText(this, "공유코드 복사 완료", Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                bottomMargin = dp(10)
            }
        }
        val btnFile = makeLimbusDialogButton("파일로 저장", isCrimson = false) {
            dialog.dismiss()
            pendingFileSlotIndex = slot.slotIndex
            val safeName = slot.name.replace(Regex("[^A-Za-z0-9가-힣._-]"), "_").ifBlank { "route_${slot.slotIndex + 1}" }
            exportFileLauncher.launch("$safeName.json")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
        }
        box.addView(btnCopy)
        box.addView(btnPc)
        box.addView(btnFile)
        dialog = showLimbusDialog(box)
    }

    private fun showImportDialog(slotIndex: Int) {
        val box = makeLimbusDialogBox()
        box.addView(makeLimbusDialogTitle("가져오기"))

        lateinit var dialog: AlertDialog
        val btnCode = makeLimbusDialogButton("공유코드 붙여넣기", isCrimson = true) {
            dialog.dismiss()
            showShareCodeInputDialog(slotIndex)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                bottomMargin = dp(10)
            }
        }
        val btnFile = makeLimbusDialogButton("파일 불러오기", isCrimson = false) {
            dialog.dismiss()
            pendingFileSlotIndex = slotIndex
            importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
        }
        box.addView(btnCode)
        box.addView(btnFile)
        dialog = showLimbusDialog(box)
    }

    private fun showShareCodeInputDialog(slotIndex: Int) {
        val box = makeLimbusDialogBox()
        box.addView(makeLimbusDialogTitle("공유코드 입력"))

        val et = EditText(this).apply {
            hint = "GDB3: · GDB2: · GDB1:"
            setHintTextColor(Color.parseColor("#7D6B52"))
            setTextColor(Color.parseColor("#F4E3C2"))
            textSize = 15f
            // 긴 코드(GDB1 은 1,000자 가까이)를 붙여넣으면 칸이 한없이 늘어나 적용 버튼이
            // 화면 밖으로 밀려났다. 다섯 줄까지만 보이고 칸 안에서 스크롤한다.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            isVerticalScrollBarEnabled = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E0B0A"))
                setStroke(dp(1), Color.parseColor("#8C6B3B"))
                cornerRadius = dp(4).toFloat()
            }
        }
        box.addView(et)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
            }
        }
        lateinit var dialog: AlertDialog
        val btnCancel = makeLimbusDialogButton("취소", isCrimson = false) { dialog.dismiss() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(12) }
        }
        val btnApply = makeLimbusDialogButton("적용", isCrimson = true) {
            dialog.dismiss()
            applyImportedData(slotIndex, et.text?.toString().orEmpty())
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnApply)
        box.addView(btnRow)
        dialog = showLimbusDialog(box)
        // 키보드가 올라와도 버튼이 가려지지 않게 창을 줄인다
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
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
        reloadSlots()
        Toast.makeText(this, "가져오기 완료", Toast.LENGTH_SHORT).show()
    }
}
