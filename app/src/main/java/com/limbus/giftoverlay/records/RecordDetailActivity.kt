package com.limbus.giftoverlay.records

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.R
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RunRecordRepository
import com.limbus.giftoverlay.model.FloorEntry
import com.limbus.giftoverlay.model.RunRecord
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 기록 한 판의 상세. 층마다 그 층에서 고른 팩과 그 층에서 먹은 기프트를 묶어 보여준다.
 * 층은 최대 15개라 어댑터 없이 한 번에 그린다.
 */
class RecordDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_RECORD_ID = "record_id"

        /** 덱을 한 줄에 몇 명씩 놓을지 */
        private const val PARTY_PER_ROW = 6
    }

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var packRepository: PackRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_record_detail)

        packRepository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        val recordRepository = RunRecordRepository(this)
        val recordId = intent.getStringExtra(EXTRA_RECORD_ID)
        val record = recordId?.let { recordRepository.findById(it) }

        val titleView = findViewById<TextView>(R.id.tvDetailTitle)
        val timeView = findViewById<TextView>(R.id.tvDetailTime)
        val subView = findViewById<TextView>(R.id.tvDetailSub)
        val container = findViewById<LinearLayout>(R.id.floorContainer)

        if (record == null) {
            titleView.text = "기록 없음"
            timeView.text = ""
            subView.text = ""
            return
        }

        titleView.text = record.title
        timeView.text = RunRecord.formatElapsed(record.elapsedMs)
        val state = if (record.cleared) "클리어" else "중단됨"
        subView.text = "$state · " +
            SimpleDateFormat("yyyy년 M월 d일 HH:mm", Locale.KOREA)
                .format(Date(record.startedAtEpochMs))

        // 이 판에서 쓴 덱. 탐사 맵 하단 인격 바에서 육각 틀·체력·레벨을 뺀
        // 인격 그림만 12칸으로 잘라 6개씩 두 줄로 놓는다.
        val partyContainer = findViewById<LinearLayout>(R.id.partyContainer)
        record.partyImage?.let { name ->
            scope.launch {
                val faces = withContext(Dispatchers.IO) {
                    val file = recordRepository.imageFile(name)
                    val full = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                    full?.let { sliceFaces(it) }
                }
                if (!faces.isNullOrEmpty()) {
                    layOutParty(partyContainer, faces)
                    partyContainer.visibility = View.VISIBLE
                }
            }
        }

        val floors = record.floorsInOrder()
        if (floors.isEmpty()) {
            container.addView(bodyText("기록된 층 없음"))
            return
        }
        val laps = record.lapsByFloor()
        for (entry in floors) {
            container.addView(buildFloorSection(entry, laps[entry.floor]))
        }
    }

    private fun buildFloorSection(entry: FloorEntry, lapMs: Long?): LinearLayout {
        val density = resources.displayMetrics.density
        val pack = entry.packId?.let { packRepository.getPackById(it) }

        // 층 한 덩어리를 앱의 다른 카드와 같은 리벳 프레임에 담는다
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_rivet_btn_dark_raised)
            val pad = (density * 10f).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.bottomMargin = (density * 10f).toInt() }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            typeface = titleFont()
            text = "${entry.floor}층"
            setTextColor(0xFFF4DAA2.toInt())
            textSize = 19f
        })
        header.addView(TextView(this).apply {
            typeface = bodyFont()
            text = "  " + (pack?.packName ?: "팩 미확인")
            setTextColor(0xFF9C8A6E.toInt())
            textSize = 15.5f
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        })
        if (lapMs != null) {
            header.addView(TextView(this).apply {
                typeface = titleFont()
                text = RunRecord.formatElapsed(lapMs)
                setTextColor(0xFFC9A96E.toInt())
                textSize = 17f
            })
        }
        section.addView(header)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (density * 8f).toInt(), 0, 0)
        }

        // 왼쪽: 그 층에서 고른 팩 커버
        val coverH = (density * 108f).toInt()
        val coverW = (coverH * 195f / 360f).toInt()
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(coverW, coverH).also {
                it.marginEnd = (density * 12f).toInt()
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF1E1E26.toInt())
            contentDescription = pack?.packName ?: "팩 미확인"
        }
        row.addView(cover)
        if (pack != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { packRepository.loadPackImage(pack) }
                if (bmp != null) cover.setImageBitmap(bmp)
            }
        }

        // 오른쪽: 그 층에서 먹은 기프트 아이콘
        val giftColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        if (entry.giftIds.isEmpty()) {
            giftColumn.addView(bodyText("획득 없음"))
        } else {
            giftColumn.addView(TextView(this).apply {
                typeface = bodyFont()
                text = "${entry.giftIds.size}개"
                setTextColor(0xFF9C8A6E.toInt())
                textSize = 13.5f
            })
            val strip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (density * 6f).toInt(), 0, 0)
            }
            val iconSize = (density * 46f).toInt()
            for (giftId in entry.giftIds) {
                val iv = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).also {
                        it.marginEnd = (density * 6f).toInt()
                    }
                    setBackgroundColor(0xFF1E1E26.toInt())
                }
                strip.addView(iv)
                val gift = pack?.gifts?.firstOrNull { it.id == giftId }
                    ?: packRepository.getAllPacks()
                        .firstNotNullOfOrNull { p -> p.gifts.firstOrNull { it.id == giftId } }
                if (gift != null) {
                    iv.contentDescription = gift.name
                    scope.launch {
                        val bmp = withContext(Dispatchers.IO) { packRepository.loadGiftIcon(gift) }
                        if (bmp != null) iv.setImageBitmap(bmp)
                    }
                }
            }
            giftColumn.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            })
        }
        row.addView(giftColumn)
        section.addView(row)
        return section
    }

    /** 덱 바에서 인격 그림 12장만 잘라 돌려준다. 원본은 잘라낸 뒤 버린다. */
    private fun sliceFaces(full: Bitmap): List<Bitmap> {
        val faces = ArrayList<Bitmap>(ScreenLayoutCalculator.PARTY_SLOT_COUNT)
        for (i in 0 until ScreenLayoutCalculator.PARTY_SLOT_COUNT) {
            val r = ScreenLayoutCalculator.partyFaceRect(i, full.width, full.height) ?: continue
            runCatching {
                Bitmap.createBitmap(full, r.left, r.top, r.width(), r.height())
            }.getOrNull()?.let { faces.add(it) }
        }
        full.recycle()
        return faces
    }

    /** 6개씩 두 줄. 칸 크기는 패널 안쪽 너비에서 직접 계산해 비율을 지킨다. */
    private fun layOutParty(container: LinearLayout, faces: List<Bitmap>) {
        val density = resources.displayMetrics.density
        val gap = (density * 4f).toInt()
        // 바깥 여백 14 + 패널 패딩 12, 양쪽
        val sideInset = (density * (14 + 12) * 2f).toInt()
        val available = (resources.displayMetrics.widthPixels - sideInset).coerceAtLeast(240)
        val cellW = ((available - gap * (PARTY_PER_ROW - 1)) / PARTY_PER_ROW).coerceAtLeast(16)
        val first = faces.first()
        val cellH = (cellW * first.height / first.width.coerceAtLeast(1)).coerceAtLeast(16)

        var row: LinearLayout? = null
        faces.forEachIndexed { index, face ->
            if (index % PARTY_PER_ROW == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { if (index > 0) it.topMargin = gap }
                }
                container.addView(row)
            }
            row?.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(cellW, cellH).also {
                    if (index % PARTY_PER_ROW > 0) it.marginStart = gap
                }
                scaleType = ImageView.ScaleType.FIT_XY
                contentDescription = null
                setImageBitmap(face)
            })
        }
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        typeface = bodyFont()
        this.text = text
        setTextColor(0xFF7A6A52.toInt())
        textSize = 14.5f
    }

    private fun titleFont(): Typeface =
        runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull()
            ?: Typeface.DEFAULT_BOLD

    private fun bodyFont(): Typeface =
        runCatching { ResourcesCompat.getFont(this, R.font.limbus_title) }.getOrNull()
            ?: Typeface.DEFAULT

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
