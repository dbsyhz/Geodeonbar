package com.limbus.giftoverlay.records

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.R
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RunRecordRepository
import com.limbus.giftoverlay.model.FloorEntry
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackData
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


        /** 층 카드의 팩 커버 높이(dp) */
        // 72dp 의 2/3. 커버가 기프트 틀보다 커서 층마다 아래가 비었다.
        private const val COVER_HEIGHT_DP = 48f

        /**
         * 인격 그림을 밝게 올리는 세기(0~255).
         *
         * 덱 카드 그림은 어두운 편이라 작게 줄이면 더 어두워 보인다. 같은
         * 그림을 스크린 합성으로 한 번 덧그려 중간 밝기만 끌어올린다.
         * 곱셈이 아니라 스크린이라 검은 자리는 검게, 흰 자리는 희게 남는다.
         * 실측 평균 밝기 82 가 이 값에서 약 102 가 된다.
         */
        private const val FACE_LIFT_ALPHA = 102

        /** 기프트 아이콘 한 변(dp). 예전 46 의 절반이다. */
        private const val GIFT_ICON_DP = 23f

        /** 기프트 틀을 카드 위로 띄운 높이(dp). 그 자리에 그늘이 깔린다. */
        private const val GIFT_FRAME_LIFT_DP = 3f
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
        shownRecordId = recordId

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
        timeView.text = RunRecord.formatTotal(record.elapsedMs)
        val state = if (record.clearedByFloor()) "클리어" else "중단됨"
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
                    full?.let { sliceFaces(it, record.partyGrid) }
                }
                if (!faces.isNullOrEmpty()) {
                    layOutParty(partyContainer, faces)
                    partyContainer.visibility = View.VISIBLE
                }
            }
        }

        val observed = record.observedGifts.mapNotNull { packRepository.getObservationGift(it) }
        if (observed.isNotEmpty()) {
            container.addView(buildObservedSection(observed.map { it.asGiftData() }))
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
            setBackgroundResource(R.drawable.bg_btn_normal)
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
                text = RunRecord.formatLap(lapMs)
                setTextColor(0xFFC9A96E.toInt())
                textSize = 15f
            })
        }
        section.addView(header)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (density * 8f).toInt(), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // 왼쪽: 그 층에서 고른 팩 커버
        val coverH = (density * COVER_HEIGHT_DP).toInt()
        val coverW = (coverH * 195f / 360f).toInt()
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(coverW, coverH).also {
                it.marginEnd = (density * 10f).toInt()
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

        // 오른쪽: 팩 커버 옆에 틀을 하나 두고 그 안에 아이콘만 줄 세운다.
        // 틀 높이는 커버에 맞춰, 한 층이 한 덩어리로 읽히게 한다.
        val giftFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 아이콘은 틀 위쪽부터 쌓는다. '획득 없음' 은 틀 한가운데에 둔다.
            gravity = if (entry.giftIds.isEmpty()) Gravity.CENTER else Gravity.TOP
            setBackgroundResource(R.drawable.bg_gift_frame)
            // 틀 아래 2dp 는 그늘 자리다. 그만큼 아래 여백을 더 준다.
            val p = (density * 8f).toInt()
            setPadding(p, p, p, p + (density * GIFT_FRAME_LIFT_DP).toInt())
            minimumHeight = coverH + (density * GIFT_FRAME_LIFT_DP).toInt()
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        if (entry.giftIds.isEmpty()) {
            giftFrame.addView(bodyText("획득 없음"))
        } else {
            layOutGifts(giftFrame, entry.giftIds, pack, onLongPress = { id, name ->
                confirmRemoveGift(entry, id, name)
            })
        }
        row.addView(giftFrame)
        section.addView(row)
        return section
    }

    private var shownRecordId: String? = null

    /**
     * 기프트를 길게 누르면 들어온 경로를 보여 주고, 안 먹은 것이면 뺀다. 진행 중이거나
     * 이어하기를 기다리는 판이면 서비스에도 알려 오버레이 체크를 푼다.
     */
    private fun confirmRemoveGift(entry: FloorEntry, giftId: String, name: String) {
        val recordId = shownRecordId ?: return
        val source = entry.giftSources?.get(giftId)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(name)
            .setMessage(source ?: "경로 기록 없음")
            .setNegativeButton("닫기", null)
            .setPositiveButton("빼기") { _, _ ->
                val repo = RunRecordRepository(this)
                repo.findById(recordId)?.let { rec -> repo.save(repo.removeGift(rec, entry.floor, giftId)) }
                if (com.limbus.giftoverlay.service.OverlayCaptureService.isServiceRunning) {
                    runCatching {
                        startService(android.content.Intent(this, com.limbus.giftoverlay.service.OverlayCaptureService::class.java).apply {
                            action = com.limbus.giftoverlay.service.OverlayCaptureService.ACTION_REMOVE_GIFT
                            putExtra(com.limbus.giftoverlay.service.OverlayCaptureService.EXTRA_RECORD_ID, recordId)
                            putExtra(com.limbus.giftoverlay.service.OverlayCaptureService.EXTRA_FLOOR, entry.floor)
                            putExtra(com.limbus.giftoverlay.service.OverlayCaptureService.EXTRA_GIFT_ID, giftId)
                        })
                    }
                }
                recreate()
            }
            .show()
    }

    /** 판 시작에 관측으로 가져간 기프트. 층 카드와 같은 틀에 팩 커버 없이 둔다. */
    private fun buildObservedSection(gifts: List<GiftData>): LinearLayout {
        val density = resources.displayMetrics.density
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_btn_normal)
            val pad = (density * 10f).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.bottomMargin = (density * 10f).toInt() }
        }
        section.addView(TextView(this).apply {
            typeface = titleFont()
            text = "관측"
            setTextColor(0xFFF4DAA2.toInt())
            textSize = 19f
        })
        val giftFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_gift_frame)
            val p = (density * 8f).toInt()
            setPadding(p, p, p, p + (density * GIFT_FRAME_LIFT_DP).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = (density * 8f).toInt() }
        }
        layOutGifts(giftFrame, gifts.map { it.id }, null, withCover = false) { id ->
            gifts.firstOrNull { it.id == id }
        }
        section.addView(giftFrame)
        return section
    }

    /**
     * 기프트 아이콘을 틀 안에 두 줄로 나눈다.
     *
     * 한 줄로 길게 늘어놓으면 커버 옆이 가늘고 길어져서 층이 한 덩어리로
     * 읽히지 않는다. 아이콘을 절반 크기로 줄이고 개수를 두 줄에 고르게
     * 나누면 커버와 높이가 맞는 네모 덩어리가 된다. 폭이 모자라면
     * 들어가는 만큼만 한 줄에 놓고 줄을 더 쓴다.
     */
    private fun layOutGifts(
        frame: LinearLayout,
        giftIds: List<String>,
        pack: PackData?,
        withCover: Boolean = true,
        onLongPress: ((String, String) -> Unit)? = null,
        resolve: ((String) -> GiftData?)? = null
    ) {
        val density = resources.displayMetrics.density
        val iconSize = (density * GIFT_ICON_DP).toInt()
        val gap = (density * 5f).toInt()

        // 바깥 여백 14 + 패널 패딩 12 + 층 카드 패딩 10 (양쪽) + 틀 패딩 8 (양쪽)
        // + 커버 폭과 커버 오른쪽 여백
        val coverH = (density * COVER_HEIGHT_DP).toInt()
        val coverW = (coverH * 195f / 360f).toInt()
        val inset = (density * ((14 + 12 + 10 + 8) * 2f + 10f)).toInt() + (if (withCover) coverW else 0)
        val available = (resources.displayMetrics.widthPixels - inset).coerceAtLeast(iconSize)
        val maxPerRow = ((available + gap) / (iconSize + gap)).coerceAtLeast(1)

        // 두 줄로 고르게. 둘 이하면 굳이 나누지 않는다. 커버가 없으면 한 줄로 둔다.
        val perRow = (if (withCover) maxOf((giftIds.size + 1) / 2, 2) else giftIds.size)
            .coerceIn(1, maxPerRow)

        var row: LinearLayout? = null
        giftIds.forEachIndexed { index, giftId ->
            if (index % perRow == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { if (index > 0) it.topMargin = gap }
                }
                frame.addView(row)
            }
            // 루트 만들기의 기프트 칸과 같은 인격 그림 금테를 두른다.
            // 바닥은 칠하지 않는다. 틀(bg_gift_frame)의 갈색이 그대로 비쳐야
            // 아이콘 뒤만 검은 네모로 뜨지 않는다.
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).also {
                    if (index % perRow > 0) it.marginStart = gap
                }
                foreground = IdentityFrameDrawable(density, fillCorners = false)
                scaleType = ImageView.ScaleType.FIT_CENTER
                val inset = (density * 2f).toInt()
                setPadding(inset, inset, inset, inset)
            }
            row?.addView(iv)

            val gift = resolve?.invoke(giftId)
                ?: pack?.gifts?.firstOrNull { it.id == giftId }
                ?: packRepository.resolveGift(giftId)
            if (onLongPress != null) {
                iv.setOnLongClickListener { onLongPress(giftId, gift?.name ?: giftId); true }
            }
            if (gift != null) {
                iv.contentDescription = gift.name
                KeywordMark.attach(iv, packRepository.keywordOf(gift))
                TierMark.attach(iv, packRepository.tierOf(gift))
                // 테마팩 고유가 아닌 기프트('g<게임 id>')는 아이콘이 저장소에 없을 수 있다.
                val common = giftId.startsWith(PackRepository.COMMON_GIFT_PREFIX)
                scope.launch {
                    // 관측 기프트 아이콘은 앱에 들어 있지 않고, 고르는 화면에서 본 것만
                    // 기기에 있다. 없으면 저장소에서 받는다.
                    val bmp = withContext(Dispatchers.IO) {
                        if (resolve != null || common) packRepository.loadGiftIconRemoteOrCache(gift)
                        else packRepository.loadGiftIcon(gift)
                    }
                    if (bmp != null) iv.setImageBitmap(bmp)
                    else iv.setImageDrawable(GiftNameDrawable(gift.name, density))
                }
            }
        }
    }

    /**
     * 인격 그림 12장을 잘라 돌려준다. 원본은 잘라낸 뒤 버린다.
     *
     * 덱 편성 화면에서 뜬 격자는 이미 칸마다 반듯하게 들어 있으므로 6x2 로만
     * 나누면 된다. 밝은 화면에서 찍힌 그림이라 밝기도 손대지 않는다.
     * 옛 기록의 덱 바는 어두운 화면에서 찍혀서 펴 줘야 한다.
     */
    private fun sliceFaces(full: Bitmap, grid: Boolean): List<Bitmap> {
        if (grid) return sliceGrid(full)
        val lifted = autoLevel(full)
        val faces = ArrayList<Bitmap>(ScreenLayoutCalculator.PARTY_SLOT_COUNT)
        for (i in 0 until ScreenLayoutCalculator.PARTY_SLOT_COUNT) {
            val r = ScreenLayoutCalculator.partyFaceRect(i, lifted.width, lifted.height) ?: continue
            runCatching {
                Bitmap.createBitmap(lifted, r.left, r.top, r.width(), r.height())
            }.getOrNull()?.let { faces.add(it) }
        }
        if (lifted !== full) lifted.recycle()
        full.recycle()
        return faces
    }

    /**
     * 6x2 격자를 칸 수대로 나누되, 칸마다 인격 그림만 남게 더 좁힌다.
     *
     * 칸 전체를 그대로 쓰면 게임이 그려 둔 금색 장식 테두리와 동기화 갈매기,
     * 별 배지, Lv, 인격 이름까지 따라 들어온다. 작게 줄여 놓으면 뭉개진
     * 덩어리로 보여서 눈에 덜 띄지만, 그림 하나하나가 엉성해 보이는 원인이다.
     */
    private fun sliceGrid(full: Bitmap): List<Bitmap> {
        val cols = ScreenLayoutCalculator.DECK_CARD_COLUMNS
        val rows = ScreenLayoutCalculator.PARTY_SLOT_COUNT / cols
        val cellW = full.width / cols
        val cellH = full.height / rows
        if (cellW < 8 || cellH < 8) {
            full.recycle()
            return emptyList()
        }
        val insetX = (ScreenLayoutCalculator.DECK_FACE_LEFT * cellW).toInt()
        val insetY = (ScreenLayoutCalculator.DECK_FACE_TOP * cellH).toInt()
        val faceW = ((ScreenLayoutCalculator.DECK_FACE_RIGHT -
            ScreenLayoutCalculator.DECK_FACE_LEFT) * cellW).toInt()
            .coerceIn(1, cellW - insetX)
        val faceH = ((ScreenLayoutCalculator.DECK_FACE_BOTTOM -
            ScreenLayoutCalculator.DECK_FACE_TOP) * cellH).toInt()
            .coerceIn(1, cellH - insetY)

        val faces = ArrayList<Bitmap>(ScreenLayoutCalculator.PARTY_SLOT_COUNT)
        for (i in 0 until ScreenLayoutCalculator.PARTY_SLOT_COUNT) {
            runCatching {
                Bitmap.createBitmap(
                    full,
                    (i % cols) * cellW + insetX,
                    (i / cols) * cellH + insetY,
                    faceW,
                    faceH
                )
            }.getOrNull()?.let { faces.add(liftFace(it)) }
        }
        full.recycle()
        return faces
    }

    /**
     * 인격 그림을 한 단계 밝게 올린다.
     *
     * 같은 그림을 스크린 합성으로 한 번 덧그린다. 밝기를 일괄로 더하면
     * 검은 자리가 들뜨고, 곱하면 밝은 자리가 날아간다. 스크린은 양 끝을
     * 그대로 두고 중간만 끌어올린다.
     */
    private fun liftFace(src: Bitmap): Bitmap {
        val out = runCatching {
            Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return src
        val canvas = Canvas(out)
        canvas.drawBitmap(src, 0f, 0f, null)
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply {
            alpha = FACE_LIFT_ALPHA
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        })
        src.recycle()
        return out
    }

    /**
     * 인격 바는 게임 화면이 어두울 때 찍히면 그대로 어둡게 남는다.
     * 밝기 분포의 2~98% 구간을 펴고 채도를 조금 올린다. 이미 밝게 찍힌
     * 그림은 늘릴 폭이 없어 그대로 돌려보낸다.
     */
    private fun autoLevel(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 8 || h < 8) return src
        val step = (minOf(w, h) / 120).coerceAtLeast(1)
        val hist = IntArray(256)
        var total = 0
        val row = IntArray(w)
        var y = 0
        while (y < h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val p = row[x]
                val l = ((p shr 16 and 0xFF) * 299 +
                    (p shr 8 and 0xFF) * 587 +
                    (p and 0xFF) * 114) / 1000
                hist[l]++
                total++
                x += step
            }
            y += step
        }
        if (total == 0) return src

        var acc = 0
        var lo = 0
        val loCut = (total * 0.02f).toInt()
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= loCut) { lo = i; break }
        }
        acc = 0
        var hi = 255
        val hiCut = (total * 0.98f).toInt()
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= hiCut) { hi = i; break }
        }
        if (hi - lo < 12) return src
        val scale = (236f / (hi - lo)).coerceIn(1f, 2.9f)
        if (scale <= 1.03f) return src
        val shift = -lo * scale + 6f

        val matrix = ColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, shift,
                0f, scale, 0f, 0f, shift,
                0f, 0f, scale, 0f, shift,
                0f, 0f, 0f, 1f, 0f
            )
        )
        matrix.postConcat(ColorMatrix().apply { setSaturation(1.18f) })

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            src, 0f, 0f,
            Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(matrix)
            }
        )
        return out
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
                foreground = IdentityFrameDrawable(density)
            })
        }
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        typeface = bodyFont()
        this.text = text
        setTextColor(0xFF7A6A52.toInt())
        textSize = 12.5f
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
