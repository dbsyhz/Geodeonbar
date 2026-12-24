package com.limbus.giftoverlay.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.limbus.giftoverlay.BuildConfig
import com.limbus.giftoverlay.R
import com.limbus.giftoverlay.util.DiagnosticLog
import com.limbus.giftoverlay.MainActivity
import com.limbus.giftoverlay.data.GiftPlacement
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.model.Sinners
import com.limbus.giftoverlay.model.RunState
import com.limbus.giftoverlay.ocr.ScreenAnalyzer
import com.limbus.giftoverlay.ocr.ScreenAnalyzer.ScreenKind
import com.limbus.giftoverlay.data.RunRecordRepository
import com.limbus.giftoverlay.model.RunRecord
import com.limbus.giftoverlay.overlay.GiftOverlayManager
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.abs

class OverlayCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.limbus.giftoverlay.ACTION_START"
        const val ACTION_STOP = "com.limbus.giftoverlay.ACTION_STOP"
        const val ACTION_RESET_RUN = "com.limbus.giftoverlay.ACTION_RESET_RUN"
        /** 기록 상세에서 기프트를 뺐다. 진행 중인 판이면 보유·기록에서도 뺀다. */
        const val ACTION_REMOVE_GIFT = "com.limbus.giftoverlay.ACTION_REMOVE_GIFT"
        const val EXTRA_RECORD_ID = "record_id"
        const val EXTRA_FLOOR = "floor"
        const val EXTRA_GIFT_ID = "gift_id"
        const val ACTION_RELOAD_DATA = "com.limbus.giftoverlay.ACTION_RELOAD_DATA"
        const val ACTION_PICK_ROUTE = "com.limbus.giftoverlay.ACTION_PICK_ROUTE"
        const val ACTION_SELECT_ROUTE = "com.limbus.giftoverlay.ACTION_SELECT_ROUTE"
        const val EXTRA_SLOT_INDEX = "slot_index"

        /** 알림 목록에 한 번에 보여 줄 루트 수. 더 있으면 끝에 몇 개 더 있는지만 알린다. */
        private const val ROUTE_PICKER_MAX_ROWS = 8

        /** 루트 줄마다 다른 요청 코드를 줘야 인텐트의 슬롯 번호가 덮이지 않는다. */
        private const val ROUTE_PICK_REQUEST_BASE = 200
        const val ACTION_SET_ALPHA = "com.limbus.giftoverlay.ACTION_SET_ALPHA"
        const val ACTION_SET_SIZE = "com.limbus.giftoverlay.action.SET_SIZE"
        const val ACTION_DISMISS_NOTIF = "com.limbus.giftoverlay.ACTION_DISMISS_NOTIF"
        const val EXTRA_AUTO_START = "auto_start"
        const val EXTRA_AUTO_START_TOKEN = "auto_start_token"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_SIZE_PROGRESS = "size_progress"
        /** 시작할 때 이어 갈 기록 id. 없으면 새로하기. */
        const val EXTRA_RESUME_RECORD_ID = "resume_record_id"

        @Volatile
        var isServiceRunning: Boolean = false

        private const val CHANNEL_ID = "limbus_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val TAG = "GeodeonbarOcr"

        /** 프레임 콜백 스로틀. 화면이 바뀌면 이 간격 안에서 바로 처리된다(기존 폴링 400ms 대기 제거). */
        private const val MIN_FRAME_INTERVAL_MS = 200L

        /** 처리 중이라 잡아 둔 장을 못 볼 때 다시 들여다보는 간격 */
        private const val HELD_RETRY_MS = 40L

        /** 어느 화면인지 못 알아본 프레임이 이만큼 연속되면 그때만 숨긴다. */
        /** 기록의 경과 시간만 갱신하는 최소 간격 */
        private const val RECORD_TOUCH_INTERVAL_MS = 30_000L

        /** 상점 스킬 갯수는 상점을 벗어나면 바로 거둬야 하므로 짧게 잡는다. */
        private const val SKILL_HIDE_STREAK = 2

        /** dHash 해밍거리가 이 이하면 '같은 화면'으로 보고 OCR 을 건너뛴다. */
        private const val DHASH_TOLERANCE = 4

        /** 팩 선택 화면에서 카드가 멈췄는지 다시 보는 간격 */
        private const val PACK_SETTLE_RECHECK_MS = 150L

        /**
         * 읽은 팩 이름의 중심이 칸 한가운데에서 이만큼 안쪽이면 자리를 잡은 것으로 본다.
         * 칸 너비를 1 로 본 값이다. 카드가 날아오는 중에는 이 값을 넘는다.
         */
        private const val PACK_COLUMN_SNAP_TOLERANCE = 0.20f

        /** 팩 하이라이트를 거두기까지 필요한 연속 판정 실패 횟수 */
        private const val PACK_HIDE_UNKNOWN_STREAK = 2

        /**
         * 테두리가 떠 있을 때 화면이 이만큼(64비트 중) 달라지면 팩 선택을 떠난 것으로 본다.
         *
         * 2340x1080 스크린샷 실측: 같은 화면에서 카드 하나가 선택되거나 버튼이
         * 강조되는 정도는 1~2비트, 화면이 통째로 넘어가면 25~31비트다. 그 사이가
         * 비어 있어 어디를 잘라도 되지만, 두 실패는 무게가 다르다. 기준이 높아
         * 늦게 잡으면 글자를 읽는 원래 경로가 받아 주지만, 기준이 낮아 잘못
         * 잡으면 테두리가 눈앞에서 깜빡인다. 그래서 전환 최솟값 25 바로 아래가
         * 아니라, 잔움직임에서 최대한 멀리 둔다.
         */
        private const val PACK_LEAVE_DHASH_JUMP = 20

        /**
         * 덱 편성 화면 한가운데가 이보다 밝으면 확인창이 덮은 것으로 본다.
         * 2340x1080 실측: 깨끗한 화면 37, 확인창이 뜨면 139 다.
         */
        /**
         * 캡처 가로 상한.
         *
         * 예전에는 평소 1280 으로 줄여 뜨고 덱 편성 화면에서만 올렸다. 그런데
         * 2340x1080 실측으로 탐사 맵의 테마팩 이름이 24px 밖에 안 된다.
         * 1280 으로 줄이면 13px 이 되는데, 한글은 한 글자에 획이 여럿 들어가
         * 그 크기에서는 제대로 읽히지 않는다. 팩 이름 오인식의 바닥 원인이다.
         *
         * 글자를 읽는 기능이 모두 같은 프레임을 쓰므로 상한 하나로 통일한다.
         * 2560 은 QHD+ 기기에서만 걸리는 선이고 1080p/FHD+ 는 원본 그대로다.
         */
        private const val CAPTURE_MAX_WIDTH = 2560

        /** 화면이 그대로여도 이 간격마다 한 번은 다시 판정한다(안전망). */
        private const val DECIDED_RECHECK_MS = 2_000L

        /** 화면이 막 움직인 뒤 한 번 더 보는 간격. 팝업이 떠오르는 중일 수 있다. */
        private const val SETTLE_RECHECK_MS = 350L

        /**
         * 획득 팝업이 떠 있는데 못 읽었으면 기다리지 않고 다음 프레임을 바로 본다.
         * 예전에는 0.25초 간격으로 여덟 번만 보고 2초를 쉬었는데, 팝업이 떠오르는
         * 애니메이션 중에 여덟 번을 다 쓰면 그 2초가 붙어 2~5초 늦게 잡혔다.
         * 프레임은 어차피 0.2초에 한 장만 받고 한 번 읽는 데 0.1~0.3초가 걸리므로
         * 0 이어도 '다 읽으면 바로 다음 장' 이 될 뿐이다.
         */
        private const val ACQUIRE_RETRY_MS = 0L

        /**
         * 쉬지 않고 다시 보는 시간 상한. 팝업은 몇 초면 닫히니 이 정도면 넉넉하다.
         * 팩 전용이 아닌 기프트처럼 끝내 못 가리는 팝업이 오래 떠 있어도
         * 이 뒤로는 평소 간격으로 돌아가 OCR 이 계속 돌지 않게 한다.
         */
        private const val ACQUIRE_RETRY_WINDOW_MS = 15_000L

        /** 획득 팝업에서 같은 후보를 이만큼 봐야 바로 받는다. */
        private const val UNKNOWN_RECHECK_MS = 600L


        private const val SEC_PREFS = "geodeonbar_internal_sec"
        private const val KEY_AUTO_START_TOKEN = "auto_start_token"

        fun getOrCreateAutoStartToken(context: Context): String {
            val prefs = context.getSharedPreferences(SEC_PREFS, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_AUTO_START_TOKEN, null)
            if (!existing.isNullOrBlank()) return existing
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val created = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_AUTO_START_TOKEN, created).apply()
            return created
        }

        fun verifyAutoStartToken(context: Context, candidate: String?): Boolean {
            if (candidate.isNullOrBlank()) return false
            val expected = context.getSharedPreferences(SEC_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_AUTO_START_TOKEN, null) ?: return false
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                candidate.toByteArray(Charsets.UTF_8)
            )
        }

        fun showStandbyNotification(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "거던바",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(channel)
            }
            val startIntent = PendingIntent.getActivity(
                context, 10,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_AUTO_START, true)
                    putExtra(EXTRA_AUTO_START_TOKEN, getOrCreateAutoStartToken(context))
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val dismissIntent = PendingIntent.getService(
                context, 11,
                Intent(context, OverlayCaptureService::class.java).setAction(ACTION_DISMISS_NOTIF),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("거던바 대기 중")
                .setContentText("눌러서 바로 오버레이 및 자동 인식 시작")
                .setOngoing(true)
                .setContentIntent(startIntent)
                .addAction(0, "시작하기", startIntent)
                .addAction(0, "알림 닫기", dismissIntent)
                .build()
            runCatching { nm.notify(NOTIF_ID, notif) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var repository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private lateinit var recordRepository: RunRecordRepository
    private var activePreset: RoutePreset = RoutePreset()

    /** 알림을 다시 그릴 때 본문을 잃지 않도록 마지막 문구를 들고 있는다. */
    private var lastStatusText: String = "대기 중"
    private lateinit var overlayManager: GiftOverlayManager

    /** 한 판의 시작 시각(기기 가동 시간 기준). 0 이면 진행 중인 판이 없다. */
    private var runStartedAtMs: Long = 0L

    /**
     * 판은 시작됐는데(1층 테마팩 선택) 시간은 아직 안 잰다. 1층 지도가 처음 뜨는 순간
     * 재기 시작한다. 팩을 고르는 시간은 넣지 않는다.
     */
    private var runTimerPending = false

    /** 판이 끝났을 때의 최종 경과 시간. null 이면 아직 진행 중이다. */
    private var runFinishedElapsedMs: Long? = null

    /** 진행 중인 판의 기록. 1층 진입에서 만들어지고 판이 도는 동안 덮어쓴다. */
    private var activeRecord: RunRecord? = null

    /** 팩 추천 진단 줄을 남긴 마지막 층(층마다 한 번만) */
    private var lastPackPlanLogFloor: Int? = null

    /** 못 읽은 카드가 있어 이미 남긴 팩 선택 화면(층 + 읽은 팩). 같은 화면을 거듭 남기지 않는다. */
    private var savedPackMissKey = ""

    /** 다음 프레임에서 오버레이를 다시 그린다(기록에서 기프트를 뺐을 때). */
    @Volatile private var forceOverlayRefresh = false

    /** 이어하기로 고른 기록. 첫 던전 지도에서 맞는 판인지 확인되면 activeRecord 가 된다. */
    private var resumeCandidate: RunRecord? = null

    /** 덱 편성 화면에서 떠 둔 카드 그림. 판이 시작되면 기록에 붙이고 비운다. */
    private var pendingDeckGrid: Bitmap? = null

    /** 지금 들고 있는 덱 그림이 멈춘 화면에서 뜬 것인지 */
    private var pendingDeckStill = false


    /** 획득 팝업이 떠 있는데 무엇인지 못 가려낸 연속 횟수 */
    private var acquireRetryStreak = 0
    /** 획득 팝업을 못 읽고 다시 보기 시작한 시각 */
    private var acquireRetrySinceMs = 0L

    /** 기록에 경과 시간을 마지막으로 반영한 시각. 파일 쓰기를 30초에 한 번으로 묶는다. */
    private var lastRecordTouchAtMs: Long = 0L
    private lateinit var analyzer: ScreenAnalyzer

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val captureLock = Any()

    // 프레임 콜백 전용 스레드 (60fps 로 들어오는 콜백을 메인 스레드에서 받지 않도록)
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    @Volatile private var frameInFlight = false

    /** 연달아 아무 화면도 못 알아본 프레임 수. 길어지면 프레임 간격을 늘린다. */
    @Volatile private var unknownStreak = 0

    /**
     * 프레임 사이 최소 간격. 12/23 진단에서 판 하나 동안 분석 시간의 70% 가 아무 화면도 아닌
     * 프레임(대부분 전투 연출)에 들었다. 그런 프레임(전투 화면 포함)이 6장 넘게 이어지면 0.5초, 20장 넘게
     * 이어지면 1초마다 본다. 알아보는 화면이 나오면 바로 0.2초로 돌아간다. 화면이 멈추면
     * 버린 마지막 장을 잡아 두었다가 보므로, 늦어도 이 간격 안에는 본다.
     */
    private fun minFrameIntervalMs(): Long = when {
        unknownStreak >= 20 -> 1000L
        unknownStreak >= 6 -> 500L
        else -> MIN_FRAME_INTERVAL_MS
    }

    /**
     * 간격 제한이나 처리 중이라 버린 프레임 가운데 마지막 것. 화면이 멈추면 새 프레임이 아예
     * 오지 않으므로, 움직임이 끝난 마지막 장을 버리면 멈춘 화면을 한 번도 못 본다.
     * 획득 팝업이 떠오르는 도중 한 장만 읽고 다 뜬 팝업은 못 봐서 한 번 읽기로 끝나고
     * 놓쳤다(제보 12/22: 흑염 파이프·메트로놈·부러진 창날·불 꺼진 랜턴·슬픈 봉제인형·
     * 털방울 모자가 전부 보유 목록에서야 들어감). 버린 마지막 장을 잡아 두었다가
     * 처리가 끝나면 본다. 캡처 스레드와 [captureLock] 안에서만 만진다.
     */
    private var heldImage: Image? = null
    private val heldImageRunnable = Runnable { processHeldImage() }
    private var lastProcessedAtMs = 0L
    private var lastOrientationFixAtMs = 0L

    // '단일 앱' 캡처에서는 캡처 대상 크기가 화면 크기와 다르다. 0 이면 전체 화면 캡처.
    private var capturedContentWidth = 0
    private var capturedContentHeight = 0
    @Volatile
    private var capturedContentVisible = true

    // 프레임마다 새로 할당하지 않고 재사용한다 (기존에는 초당 약 15MB 할당)
    private var reusableRaw: Bitmap? = null
    private var reusableFrame: Bitmap? = null
    private var dhashScratch: Bitmap? = null
    private val dhashPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
    private var lastDHash = 0L
    private var hasLastDHash = false
    private var nextForcedAnalyzeAtMs = 0L

    /** 층·팩·보유·오버레이 허용·획득 투표·난이도. 판정 규칙은 RunTracker 에 있다. */
    private val tracker = RunTracker { packId, floor ->
        repository.getPackById(packId)?.let { repository.difficultyHint(it, floor) } ?: Difficulty.UNKNOWN
    }
    private val runState: RunState get() = tracker.state
    private val runDifficulty: Difficulty get() = tracker.difficulty
    private var skillMissStreak = 0

    private var packHighlightActive = false

    /** 팩 하이라이트가 떠 있는 동안 판정이 연달아 실패한 횟수 */
    private var packUnknownStreak = 0

    /** 팩 선택 표시가 떠 있는 동안, 멈춘 화면에서 연달아 판정이 안 된 횟수(이름표용) */
    private var packStillUnknownStreak = 0
    private var prefetchedPackId: String? = null
    private var lastDebugSummary = ""

    private var keepStandbyNotification = true

    /** 알림의 루트 목록이 펼쳐져 있는지 */
    private var routePickerOpen = false

    private val projectionCallback = object : MediaProjection.Callback() {
        /**
         * '단일 앱' 캡처에서 대상 앱 창 크기가 바뀔 때 호출된다(Android 14+).
         * 가상 디스플레이를 이 크기에 맞추지 않으면 프레임에 레터박스가 끼어
         * 비율 기반 OCR 좌표가 전부 어긋난다.
         */
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            mainHandler.post {
                if (capturedContentWidth == width && capturedContentHeight == height) return@post
                capturedContentWidth = width
                capturedContentHeight = height
                createOrResizeVirtualDisplay()
                overlayManager.refreshLayoutForOrientationChange()
            }
        }

        /**
         * 캡처 대상 앱이 화면에서 사라졌는지 알려준다(Android 14+).
         * 단일 앱 캡처에서 다른 앱으로 전환하면 오버레이를 즉시 거둔다.
         */
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            capturedContentVisible = isVisible
            if (!isVisible) {
                mainHandler.post {
                    tracker.hideOverlay()
                    packHighlightActive = false
                    overlayManager.hideAll()
                }
            }
        }

        override fun onStop() {
            mainHandler.post {
                stopProjectionResources()
                overlayManager.hideAll()
                isServiceRunning = false
                stopForegroundCompat()
                if (keepStandbyNotification) {
                    showStandbyNotification(this@OverlayCaptureService)
                }
                stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        repository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        routeRepository = RoutePresetRepository(this)
        recordRepository = RunRecordRepository(this)
        // 지난번에 1층 지도를 보기 전에 끝난(앱이 꺼진 것 포함) 판의 기록을 치운다
        runCatching { recordRepository.deleteRunsWithoutMap() }
        activePreset = routeRepository.getSelectedPreset()
        overlayManager = GiftOverlayManager(this, repository)
        analyzer = ScreenAnalyzer(repository)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                activePreset = routeRepository.getSelectedPreset()
                startForegroundWithType("거울 던전 화면 인식 대기 중")
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val prefs = getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                val savedSize = prefs.getInt("overlay_size_progress", 30)
                val alpha = intent.getFloatExtra(EXTRA_ALPHA, 1.0f)
                val sizeProgress = intent.getIntExtra(EXTRA_SIZE_PROGRESS, savedSize)
                overlayManager.setAlpha(alpha)
                overlayManager.setSizeProgress(sizeProgress)
                overlayManager.hideAll()
                if (resultCode == Activity.RESULT_OK && data != null) {
                    isServiceRunning = true
                    prepareResume(intent.getStringExtra(EXTRA_RESUME_RECORD_ID))
                    startProjection(resultCode, data)
                } else {
                    isServiceRunning = false
                        stopSelf()
                }
            }

            ACTION_SET_ALPHA -> {
                val alpha = intent.getFloatExtra(EXTRA_ALPHA, 1.0f)
                overlayManager.setAlpha(alpha)
            }

            ACTION_SET_SIZE -> {
                val sizeProgress = intent.getIntExtra(EXTRA_SIZE_PROGRESS, 30)
                overlayManager.setSizeProgress(sizeProgress)
            }



            ACTION_REMOVE_GIFT -> {
                val recordId = intent.getStringExtra(EXTRA_RECORD_ID)
                val floor = intent.getIntExtra(EXTRA_FLOOR, -1)
                val giftId = intent.getStringExtra(EXTRA_GIFT_ID)
                if (recordId != null && giftId != null && floor > 0) {
                    serviceScope.launch {
                        activeRecord?.takeIf { it.id == recordId }?.let { rec ->
                            val updated = recordRepository.removeGift(rec, floor, giftId)
                            activeRecord = updated
                            runCatching { recordRepository.save(updated) }
                            tracker.removeGift(giftId)
                        }
                        resumeCandidate?.takeIf { it.id == recordId }?.let { rec ->
                            resumeCandidate = recordRepository.removeGift(rec, floor, giftId)
                            tracker.removeGift(giftId)
                        }
                        forceOverlayRefresh = true
                        DiagnosticLog.write(this@OverlayCaptureService, "사용자가 기록에서 뺌: $giftId (${floor}층)")
                    }
                }
            }

            ACTION_RESET_RUN -> {
                tracker.reset()
                packHighlightActive = false
                prefetchedPackId = null
                hasLastDHash = false
                nextForcedAnalyzeAtMs = 0L
                lastDebugSummary = ""
                overlayManager.hideAll()
                runStartedAtMs = 0L
                runTimerPending = false
                runFinishedElapsedMs = null
                // 진행 중이던 기록은 지우지 않는다. 마지막으로 측정된 시간까지
                // 남은 '중도 포기한 판'으로 기록 탭에 남는다. 1층 지도 전이면 지운다.
                dropRecordIfNoMap()
                activeRecord = null
                resumeCandidate = null
                lastRecordTouchAtMs = 0L
                updateNotification("새 판 대기 중")
            }

            // 앱을 열지 않고 알림에서 루트를 바꾼다.
            // 판 도중에 프리셋을 잘못 고른 걸 알았을 때 쓰라고 둔 것이라
            // 판 상태는 건드리지 않는다.
            // 알림 안에서 목록을 폈다 접는다. 앱을 열지 않으므로 게임은 그대로 떠 있다.
            ACTION_PICK_ROUTE -> {
                routePickerOpen = !routePickerOpen
                updateNotification(lastStatusText)
            }

            ACTION_SELECT_ROUTE -> {
                val slot = intent.getIntExtra(EXTRA_SLOT_INDEX, -1)
                if (slot >= 0) {
                    routeRepository.setSelectedSlotIndex(slot)
                    activePreset = routeRepository.getSelectedPreset()
                    // 판 도중에 바꿨으면 지금 층의 목표도 새 루트 기준으로 다시 띄운다
                    if (overlayManager.isVisible() &&
                        (runState.currentFloor != null || runState.currentPackId != null)
                    ) {
                        val pack = repository.getPackById(runState.currentPackId)
                        val targets = routeRepository.getTargetGiftIdsForPack(
                            activePreset, pack?.packId, runState.currentFloor
                        )
                        overlayManager.showOrUpdate(pack, runState.acquiredGiftIds, targets)
                    }
                }
                routePickerOpen = false
                updateNotification(lastStatusText)
            }

            ACTION_RELOAD_DATA -> {
                repository.reload()
                prefetchedPackId = null
                tracker.onDataReloaded()
                activePreset = routeRepository.getSelectedPreset()
                if (overlayManager.isVisible() && (runState.currentFloor != null || runState.currentPackId != null)) {
                    val pack = repository.getPackById(runState.currentPackId)
                    val targets = routeRepository.getTargetGiftIdsForPack(activePreset, pack?.packId, runState.currentFloor)
                    overlayManager.showOrUpdate(pack, runState.acquiredGiftIds, targets)
                }
            }

            ACTION_STOP -> {
                keepStandbyNotification = true
                stopProjectionResources()
                overlayManager.hideAll()
                isServiceRunning = false
                stopForegroundCompat()
                showStandbyNotification(this)
                stopSelf()
            }

            ACTION_DISMISS_NOTIF -> {
                keepStandbyNotification = false
                stopProjectionResources()
                overlayManager.hideAll()
                isServiceRunning = false
                stopForegroundCompat()
                val nm = getSystemService(NotificationManager::class.java)
                nm.cancel(NOTIF_ID)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithType(statusText: String) {
        val notification = buildNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 기기 회전(좌/우 가로 전환) 시 S26 울트라 펀치홀 방향에 맞춰 오버레이·캡처 해상도 재계산
        overlayManager.refreshLayoutForOrientationChange()
        if (mediaProjection != null) {
            createOrResizeVirtualDisplay()
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        stopProjectionResources()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        // Android 14+(API 34+)에서는 createVirtualDisplay 호출 전에 반드시 콜백을 등록해야 크래시가 나지 않음
        projection.registerCallback(projectionCallback, mainHandler)
        mediaProjection = projection

        // 폴링 대신 프레임이 생길 때 콜백으로 받는다. VirtualDisplay 는 화면이 바뀔 때 프레임을
        // 내보내므로 전환 직후 첫 프레임을 즉시 받고, 화면이 멈춰 있으면 콜백 자체가 오지 않는다.
        val thread = HandlerThread("GeodeonbarCapture").also { it.start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)

        createOrResizeVirtualDisplay()
    }

    private val frameListener = ImageReader.OnImageAvailableListener { reader ->
        val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            ?: return@OnImageAvailableListener
        val now = SystemClock.elapsedRealtime()
        val minInterval = minFrameIntervalMs()
        if (frameInFlight || now - lastProcessedAtMs < minInterval) {
            // 지금은 못 보지만 마지막 장일 수 있으니 하나만 잡아 둔다. 앞서 잡아 둔 것은
            // 닫는다(버퍼를 비우지 않으면 VirtualDisplay 가 프레임 생산을 멈춘다).
            synchronized(captureLock) {
                heldImage?.close()
                heldImage = image
            }
            val wait = if (frameInFlight) HELD_RETRY_MS
            else (minInterval - (now - lastProcessedAtMs)).coerceAtLeast(1L)
            captureHandler?.let {
                it.removeCallbacks(heldImageRunnable)
                it.postDelayed(heldImageRunnable, wait)
            }
            return@OnImageAvailableListener
        }
        synchronized(captureLock) {
            heldImage?.close()
            heldImage = null
        }
        captureHandler?.removeCallbacks(heldImageRunnable)
        startFrame(image, now)
    }

    /** 잡아 둔 마지막 장을 본다. 그 뒤로 새 프레임이 왔으면 그쪽이 이미 대신했다. */
    private fun processHeldImage() {
        if (frameInFlight) {
            captureHandler?.postDelayed(heldImageRunnable, HELD_RETRY_MS)
            return
        }
        val image = synchronized(captureLock) {
            heldImage.also { heldImage = null }
        } ?: return
        startFrame(image, SystemClock.elapsedRealtime())
    }

    private fun startFrame(image: Image, now: Long) {
        val frame = try {
            copyImageToReusableBitmap(image)
        } finally {
            image.close()
        } ?: return

        lastProcessedAtMs = now
        frameInFlight = true
        serviceScope.launch {
            try {
                processFrame(frame)
            } catch (_: Throwable) {
                // 한 프레임 실패가 루프를 끊지 않도록 삼킨다
            } finally {
                frameInFlight = false
            }
        }
    }

    /**
     * ImageReader 의 rowStride 패딩을 포함한 크기로 비트맵 하나를 잡아두고 계속 재사용한다.
     * 패딩이 없으면 복사 한 번으로 끝나고, 있으면 재사용 비트맵 두 개 사이에서만 blit 한다.
     */
    private fun copyImageToReusableBitmap(image: Image): Bitmap? = runCatching {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride.coerceAtLeast(1)
        val paddedWidth = (plane.rowStride / pixelStride).coerceAtLeast(image.width)

        var raw = reusableRaw
        if (raw == null || raw.width != paddedWidth || raw.height != image.height) {
            raw?.recycle()
            raw = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            reusableRaw = raw
        }
        buffer.rewind()
        raw.copyPixelsFromBuffer(buffer)

        if (paddedWidth == image.width) return@runCatching raw

        var cropped = reusableFrame
        if (cropped == null || cropped.width != image.width || cropped.height != image.height) {
            cropped?.recycle()
            cropped = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            reusableFrame = cropped
        }
        val src = Rect(0, 0, image.width, image.height)
        Canvas(cropped).drawBitmap(raw, src, src, null)
        cropped
    }.getOrNull()

    private fun createOrResizeVirtualDisplay() {
        val projection = mediaProjection ?: return
        val metrics = ScreenLayoutCalculator.getSafeMetrics(this)
        // 단일 앱 캡처면 대상 창 크기, 전체 화면 캡처면 디스플레이 크기를 기준으로 잡는다
        val srcW = if (capturedContentWidth > 0) capturedContentWidth else metrics.widthPx
        val srcH = if (capturedContentHeight > 0) capturedContentHeight else metrics.heightPx
        val scale = if (srcW > CAPTURE_MAX_WIDTH) CAPTURE_MAX_WIDTH.toFloat() / srcW else 1f
        val capW = (srcW * scale).toInt().coerceAtLeast(320)
        val capH = (srcH * scale).toInt().coerceAtLeast(180)
        val dpi = resources.displayMetrics.densityDpi

        synchronized(captureLock) {
            val oldReader = imageReader
            runCatching { oldReader?.setOnImageAvailableListener(null, null) }
            heldImage?.close()
            heldImage = null
            // 하나를 잡아 둔 채로도 새 프레임을 받을 수 있게 한 칸 더 둔다.
            val newReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
            newReader.setOnImageAvailableListener(frameListener, captureHandler)
            imageReader = newReader
            // 해상도가 바뀌면 재사용 비트맵과 화면 해시를 초기화한다
            hasLastDHash = false
            nextForcedAnalyzeAtMs = 0L

            val existingDisplay = virtualDisplay
            if (existingDisplay != null) {
                // Android 14+(API 34+)에서는 같은 MediaProjection으로 createVirtualDisplay를 재호출할 수 없으므로 resize + setSurface 사용
                runCatching {
                    existingDisplay.resize(capW, capH, dpi)
                    existingDisplay.setSurface(newReader.surface)
                }.onFailure {
                    stopProjectionResources()
                    stopSelf()
                }
            } else {
                try {
                    virtualDisplay = projection.createVirtualDisplay(
                        "LimbusOverlayCapture",
                        capW,
                        capH,
                        dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        newReader.surface,
                        null,
                        mainHandler
                    )
                } catch (_: SecurityException) {
                    stopProjectionResources()
                    stopSelf()
                }
            }
            runCatching { oldReader?.close() }
        }
    }

    private suspend fun processFrame(bitmap: Bitmap) {
        if (!capturedContentVisible) {
            // 단일 앱 캡처에서 대상 앱이 화면에 없는 상태
            return
        }

        val metrics = ScreenLayoutCalculator.getSafeMetrics(this)
        val sameOrientation = (bitmap.width >= bitmap.height) == (metrics.widthPx >= metrics.heightPx)
        if (!sameOrientation) {
            // 세로(메인)에서 시작한 뒤 가로(게임)로 전환됐는데 onConfigurationChanged 가 누락된 경우.
            // 단일 앱 캡처에서는 비율이 계속 다를 수 있으므로 재조정을 1초에 한 번으로 제한한다.
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastOrientationFixAtMs > 1_000L) {
                lastOrientationFixAtMs = nowMs
                createOrResizeVirtualDisplay()
                withContext(Dispatchers.Main) {
                    overlayManager.refreshLayoutForOrientationChange()
                }
            }
            return
        }

        // 캡처 영역이 화면 전체와 같은 비율일 때만 펀치홀 인셋을 반영한다.
        // 단일 앱 캡처는 창 영역이라 인셋을 그대로 적용하면 OCR 좌표가 틀어진다.
        val frameAspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        val displayAspect = metrics.widthPx.toFloat() / metrics.heightPx.coerceAtLeast(1)
        val coversWholeDisplay = abs(frameAspect - displayAspect) < 0.02f
        val scaleX = bitmap.width.toFloat() / metrics.widthPx.coerceAtLeast(1)
        val scaledSafeLeft = if (coversWholeDisplay) (metrics.safeLeft * scaleX).toInt() else 0
        val scaledSafeRight = if (coversWholeDisplay) (metrics.safeRight * scaleX).toInt() else 0

        // 화면이 사실상 그대로면 OCR 을 돌리지 않는다. 상태가 sticky 라 건너뛰어도 안전하다.
        val now = SystemClock.elapsedRealtime()
        val hash = computeDHash(bitmap)
        // 직전 프레임과 사실상 같으면 화면이 멈춘 것이다. 팩 선택 화면의 카드가
        // 날아 들어오는 중에는 이 값이 false 라서, 강조 테두리를 아직 띄우지 않는다.
        val hashDistance = if (hasLastDHash) hammingDistance(hash, lastDHash) else 64
        val frameStill = hasLastDHash && hashDistance <= DHASH_TOLERANCE
        if (!frameStill && lastFrameWasStill) changeStartedAtMs = now
        lastFrameWasStill = frameStill

        // 테두리가 떠 있는데 화면이 확 바뀌었으면 팩을 고르고 떠난 것이다.
        // 글자를 읽어 확인할 때까지 기다리면 한 박자 늦게 사라지므로 먼저 거둔다.
        // 아직 팩 선택이었다면 바로 다음 판정에서 같은 자리에 다시 뜬다.
        // 왼쪽 위 이름표는 여기서 거두지 않는다. 카드가 날아 들어오거나 새로고침할
        // 때도 화면이 확 바뀌어 이름표가 계속 깜빡였다. 빈자리라 한 박자 남아도 된다.
        if (packHighlightActive && hashDistance >= PACK_LEAVE_DHASH_JUMP) {
            withContext(Dispatchers.Main) {
                overlayManager.hidePackFrames()
            }
        }

        if (frameStill && now < nextForcedAnalyzeAtMs) {
            return
        }
        lastDHash = hash
        hasLastDHash = true

        // 앞 판을 그만둔 것 같으면 판 밖 화면(시작 관측)도 다시 본다
        val alreadyInDungeon = tracker.inDungeon && !tracker.pendingNewRun
        val result = analyzer.analyzeFrame(
            bitmap, scaledSafeLeft, scaledSafeRight,
            skipObsCheck = alreadyInDungeon,
            currentPackId = runState.currentPackId,
            currentFloor = runState.currentFloor,
            difficulty = runDifficulty,
            frameMoving = !frameStill
        )
        // 어느 화면에도 안 맞는 프레임이 이어지면(전투 연출, 컷신) 덜 자주 본다.
        // 팝업이 열리는 중인 프레임도 UNKNOWN 이지만 그때는 바로 다시 빨리 본다.
        // 전투 화면도 읽을 것이 없으니 같이 센다(12/23 진단: 전투 2,790장에 584초).
        val quiet = (result.screen == ScreenKind.UNKNOWN && !result.debugSummary.startsWith("획득 팝업")) ||
            result.screen == ScreenKind.COMBAT
        unknownStreak = if (quiet) unknownStreak + 1 else 0

        // 디버그판: 기프트 후보가 나온 프레임을 남긴다(틀린 체크의 장면을 그대로 보려고).
        // 멈춘 팩 선택 화면에서 못 읽은 카드가 있으면 그 화면도 남긴다(어느 팩인지 보려고).
        val packMissKey = if (frameStill && result.missedPackColumns > 0)
            "${result.detectedFloor}:" + result.visiblePackSlots.map { it.packId }.sorted() else ""
        val newPackMiss = packMissKey.isNotEmpty() && packMissKey != savedPackMissKey
        if (newPackMiss) savedPackMissKey = packMissKey
        if (DiagnosticLog.enabled && (result.newlyAcquiredGiftIds.isNotEmpty() || newPackMiss)) {
            // 원본 크기 그대로 남긴다. 줄인 그림은 이름판 글자가 뭉개져 오독을 재현할 수 없었다
            // (12/21 '평등'→'담요': 1280px 로는 '을' 한 글자만 읽힘).
            val small = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            if (small != null) {
                val label = "${result.screen}${if (frameStill) "" else "_moving"}"
                serviceScope.launch(Dispatchers.IO) {
                    DiagnosticLog.saveFrame(this@OverlayCaptureService, small, label)
                }
            }
        }

        if (result.screen == ScreenKind.GIFT_ACQUIRE && result.newlyAcquiredGiftIds.isEmpty()) {
            if (acquireRetryStreak == 0) acquireRetrySinceMs = now
            acquireRetryStreak++
        } else {
            acquireRetryStreak = 0
        }

        // 판정된 화면이면 안전망 재검사 주기를 길게, 판정 실패면 짧게 잡는다
        nextForcedAnalyzeAtMs = now + when {
            // 하이라이트가 떠 있는데 판정이 흔들리면, 거둘지 말지를 빨리 가린다
            result.screen == ScreenKind.UNKNOWN && packHighlightActive -> PACK_SETTLE_RECHECK_MS
            result.screen == ScreenKind.UNKNOWN -> UNKNOWN_RECHECK_MS
            // 팩 선택 화면에서 카드가 아직 움직이는 중이면 곧 다시 본다.
            // 2초를 기다리면 멈춘 뒤에도 한참 테두리가 안 뜬다.
            result.screen == ScreenKind.PACK_SELECT && !frameStill -> PACK_SETTLE_RECHECK_MS
            // 획득 팝업은 떠 있는데 무엇인지 못 가려냈다. 글자가 아직 다 그려지지
            // 않았을 수 있으므로 기다리지 않고 다음 프레임을 본다. 다만 끝없이 돌지 않게
            // 시간으로 막는다.
            acquireRetryStreak > 0 && now - acquireRetrySinceMs <= ACQUIRE_RETRY_WINDOW_MS -> ACQUIRE_RETRY_MS
            // 방금 화면이 움직였다면 팝업이 떠오르는 중일 수 있다. 멈춘 뒤 한 번 더 본다.
            // 움직이는 동안에는 어차피 매 프레임 보므로 이 값이 비용을 늘리지 않는다.
            !frameStill -> SETTLE_RECHECK_MS
            else -> DECIDED_RECHECK_MS
        }

        // OCR 판정 근거를 디버그 빌드에서만 기록. 릴리스에서는 실행되지 않는다.
        //
        // 파일에는 매 판정을 적는다. 바뀐 순간만 적으면 "팝업을 아예 못 봤다"와
        // "보고도 딴 화면으로 봤다"가 구분되지 않는다. 검사 사이 시간 간격이
        // 보여야 둘을 가를 수 있다.
        if (BuildConfig.DEBUG && result.debugSummary.isNotBlank() &&
            result.debugSummary != lastDebugSummary
        ) {
            lastDebugSummary = result.debugSummary
            Log.d(TAG, result.debugSummary)
        }

        applyDetection(result, frameStill)
        // 처음 본 기프트가 한 번 더 확인되기를 기다린다. 멈춘 화면이라고 2초를 쉬지 않는다
        // (12/24 진단: 보유 목록에서 흑염 파이프가 2초 늦게 들어감).
        if (tracker.awaitingSecondLook) {
            nextForcedAnalyzeAtMs = minOf(nextForcedAnalyzeAtMs, now + SETTLE_RECHECK_MS)
        }
        tracker.updateDifficulty(currentPlan())

        // 판정이 상태에 어떻게 반영됐는지까지 남긴다. 읽은 값과 그 결과로
        // 바뀐 층·팩을 나란히 봐야 "잘못 읽었다"와 "읽은 값이 상태에 잘못
        // 들어갔다"를 가를 수 있다. 그래서 applyDetection 뒤에 적는다.
        if (BuildConfig.DEBUG) {
            val pack = repository.getPackById(runState.currentPackId)
            DiagnosticLog.write(
                this,
                "${result.screen} 멈춤=${if (frameStill) "y" else "n"} 차이=$hashDistance" +
                    " ${result.analyzeMs}ms(OCR ${result.ocrCalls}번 ${result.ocrMs}ms)" +
                    " | 읽음: ${result.debugSummary}" +
                    " | 상태: ${runState.currentFloor ?: "?"}층 ${pack?.packName ?: "팩없음"}" +
                " ${when (runDifficulty) {
                    Difficulty.NORMAL -> "노말"
                    Difficulty.HARD -> "하드"
                    Difficulty.UNKNOWN -> "난이도?(${tracker.normalVotes}/${tracker.hardVotes})"
                }}" +
                    " 보유${runState.acquiredGiftIds.size}"
            )
        }

        // 덱 편성 화면에서는 카드 그림을 떠 둔다. 하단 인격 바(칸당 53x48)보다
        // 네 배 크다. 아직 판이 시작되지 않았으므로 들고 있다가 시작할 때 붙인다.
        if (result.screen == ScreenKind.DECK_SELECT) {
            keepDeckGrid(bitmap, frameStill)
        }

        // 떠 둔 덱 그림이 없을 때만 쓰는 대비책. 탐사 맵의 하단 인격 바를
        // 판마다 한 번 찍는다. 덱은 판 도중 바뀌지 않으므로 한 장이면 충분하다.
        if (result.screen == ScreenKind.DUNGEON_MAP) {
            capturePartyBarOnce(bitmap, scaledSafeLeft, scaledSafeRight)
        }
    }

    /**
     * 화면 종류에 따라 가시성 상태를 전이시킨다.
     * 핵심 규칙: UNKNOWN(판정 불가)은 '맵이 아님'이 아니므로 가시성을 바꾸지 않는다.
     * 예전에는 판정 실패 2프레임이면 숨겨서 OCR 이 한 번 흔들릴 때마다 깜빡였다.
     */
    /**
     * 획득 판정에서 지금 팩에서는 나올 수 없는 테마팩 고유 기프트를 뺀다. 고유 기프트는 그
     * 팩에서만 나오므로, 다른 팩에서 '먹었다' 고 읽은 것은 오독이다(사용자 결정). 획득 팝업과
     * 이벤트만 거른다. 보유 목록은 앞 층에서 먹은 것까지 보여 주므로 거르지 않는다(기록 쪽
     * 팩 규칙이 이번 판에 지나온 팩인지 따로 본다). 지금 팩을 모르면 가릴 수 없으니 둔다.
     */
    private fun packLimitedGifts(result: ScreenAnalyzer.DetectionResult): Collection<String> {
        val ids = result.newlyAcquiredGiftIds
        if (ids.isEmpty()) return ids
        if (result.screen != ScreenKind.GIFT_ACQUIRE && result.screen != ScreenKind.EVENT_SCENE) return ids
        val packId = runState.currentPackId ?: return ids
        val (keep, blocked) = ids.partition { id ->
            val owners = runCatching { repository.getPackIdsOfGift(id) }.getOrDefault(emptySet())
            owners.isEmpty() || packId in owners || repository.isHiddenPackGift(id)
        }
        if (blocked.isNotEmpty()) {
            DiagnosticLog.write(this, "획득 막음(이 팩에서 못 나오는 고유 기프트): " +
                blocked.joinToString(",") { repository.resolveGift(it)?.name ?: it } +
                " · 지금 팩 ${repository.getPackById(packId)?.packName ?: packId}")
        }
        return keep
    }

    private suspend fun applyDetection(
        result: ScreenAnalyzer.DetectionResult,
        frameStill: Boolean = true
    ) {
        val update = tracker.apply(
            result.screen, packLimitedGifts(result), result.detectedFloor, result.detectedPackId, currentPlan(),
            exactAcquired = result.exactGiftIds
        )
        noteAcquireTiming(result, update)

        if (update.resumeRejected) {
            // 고른 기록은 그대로 '중단됨' 으로 둔다. 새 판이면 아래에서 새 기록을 연다.
            resumeCandidate = null
            DiagnosticLog.write(this, "이어하기 취소: ${result.screen} ${result.detectedFloor ?: "?"}층")
        }
        if (update.resumeConfirmed) {
            resumeCandidate?.let { rec ->
                // 꺼져 있던 동안은 빼고, 기록에 남은 시간에서 이어 잰다
                activeRecord = rec
                runStartedAtMs = SystemClock.elapsedRealtime() - rec.elapsedMs
                runTimerPending = false
                runFinishedElapsedMs = null
                lastRecordTouchAtMs = 0L
                val floor = runState.currentFloor
                DiagnosticLog.write(this, "이어하기: ${rec.title} ${floor ?: "?"}층 (${result.screen})")
                updateNotification("이어하기 · ${floor ?: "?"}층")
            }
            resumeCandidate = null
        }

        if (update.runCleared) {
            packHighlightActive = false
            prefetchedPackId = null
            withContext(Dispatchers.Main) {
                overlayManager.hideAll()
            }
            // 시간 측정을 멈춘다. 기록은 알림에 남아 다음 판이 시작될 때까지 보인다.
            if (runStartedAtMs != 0L && runFinishedElapsedMs == null) {
                val finalElapsed = SystemClock.elapsedRealtime() - runStartedAtMs
                runFinishedElapsedMs = finalElapsed
                activeRecord?.let { rec ->
                    runCatching {
                        recordRepository.save(rec.copy(elapsedMs = finalElapsed, cleared = true))
                    }
                }
            }
            dropRecordIfNoMap()
            activeRecord = null
            runTimerPending = false
            if (update.hadRunData) {
                updateNotification("탐사 종료")
            }
            return
        }

        if (update.runAbandoned) {
            // 앞 판 기록은 마지막으로 잰 시간까지 '중도 포기한 판' 으로 남는다.
            // 1층 지도도 못 보고 끝났으면 남기지 않는다.
            dropRecordIfNoMap()
            activeRecord = null
            runStartedAtMs = 0L
            runTimerPending = false
            runFinishedElapsedMs = null
            lastRecordTouchAtMs = 0L
            packHighlightActive = false
            prefetchedPackId = null
            withContext(Dispatchers.Main) { overlayManager.hideAll() }
            updateNotification("새 판 대기 중")
        }

        // 1층 지도가 처음 뜬 순간부터 잰다
        if (runTimerPending && activeRecord != null && result.screen == ScreenKind.DUNGEON_MAP) {
            runTimerPending = false
            runStartedAtMs = SystemClock.elapsedRealtime()
            runFinishedElapsedMs = null
            lastRecordTouchAtMs = 0L
            activeRecord = activeRecord?.copy(mapSeen = true)?.also { rec ->
                runCatching { recordRepository.save(rec) }
            }
            if (BuildConfig.DEBUG) DiagnosticLog.write(this, "타이머 시작: 1층 지도")
            updateNotification("1층 탐사")
        }

        updateObservedIcons(result.screen)
        updateSkillCounts(result.screen)
        touchRecordElapsed()

        if (update.newGiftIds.isNotEmpty()) {
            if (BuildConfig.DEBUG) {
                val all = repository.allGiftsForNameMatch()
                val names = update.newGiftIds.map { id -> all.firstOrNull { it.id == id }?.name ?: id }
                DiagnosticLog.write(this, "기프트 추가: ${names.joinToString(", ")}" +
                    " (${result.screen}, ${update.giftFloor ?: "?"}층)")
            }
            // 먹은 때의 층·팩에 적는다. 같은 프레임에서 층이 바뀌어도 앞 층이다.
            recordFloorProgress(update.newGiftIds, update.giftFloor, update.giftPackId, giftSource(result))
        }
        update.floorCorrectedFrom?.let { wrong ->
            val right = runState.currentFloor
            val rec = activeRecord
            if (right != null && rec != null) {
                val moved = recordRepository.moveFloor(rec, wrong, right)
                activeRecord = moved
                runCatching { recordRepository.save(moved) }
            }
            DiagnosticLog.write(this, "층 바로잡음: ${wrong}층 → ${right}층")
        }
        if (update.floorOrPackChanged) {
            recordFloorProgress(emptySet(), runState.currentFloor, runState.currentPackId)
        }
        val stateChanged = update.stateChanged

        // 테마팩 선택 화면: 오버레이 대신 계획한 팩에 황금 테두리를 띄운다
        if (result.screen == ScreenKind.PACK_SELECT) {
            val displayFloor = update.packSelectFloor
            if (update.runStarted) {
                // 1층 테마팩 선택이 한 판의 시작점이다. 시간은 1층 지도가 뜨면 잰다.
                runStartedAtMs = 0L
                runTimerPending = true
                runFinishedElapsedMs = null
                lastRecordTouchAtMs = 0L
                activeRecord = runCatching {
                    recordRepository.startRun(activePreset.name, activePreset.observedGifts)
                }.getOrNull()
                if (BuildConfig.DEBUG && activePreset.observedGifts.isNotEmpty()) {
                    val names = activePreset.observedGifts
                        .map { repository.getObservationGift(it)?.name ?: it }
                    DiagnosticLog.write(this@OverlayCaptureService,
                        "관측 기프트 ${names.joinToString(", ")}" +
                            " (팩 기프트 ${currentPlan().observedPackGiftIds.size}개 보유로)")
                }
                attachPendingDeckGrid()
                updateNotification("1층 진입")
            }
            // 이번 판 앞 층에서 이미 들어간 팩
            val visitedPackIds = displayFloor?.let { f ->
                activeRecord?.floors?.filter { it.floor < f }?.mapNotNull { it.packId }
            }.orEmpty()
            // 5~15층은 고른 순서가 추천 층이다. 그 층 팩이 화면에 있으면 그 팩 하나만
            // 테두리와 이름으로 보이고, 없거나 이미 들어갔으면 묶음 전체로 돌아간다.
            val visiblePackIds = result.visiblePackSlots.map { it.packId }
            val focusPackId = PackSelectPlan.focusPackId(
                activePreset.floors, displayFloor, visiblePackIds, visitedPackIds
            )
            val plannedPackIds = focusPackId?.let { setOf(it) }
                ?: (PackSelectPlan.plannedPackIds(activePreset.floors, displayFloor) - visitedPackIds.toSet()).toSet()
            val matchedSlots = result.visiblePackSlots.filter { it.packId in plannedPackIds }
            val matchedCenters = matchedSlots.map { it.centerXRatio }

            // 왼쪽 위 빈자리에 그 층에 둔 팩 이름 하나. 화면에 그 팩이 없어도 띄운다.
            val labelText = PackSelectPlan.labelPackIds(activePreset.floors, displayFloor, visiblePackIds, visitedPackIds)
                .mapNotNull { repository.getPackById(it)?.packName }
                .joinToString(" · ")
                .ifBlank { null }
            // 디버그: 층마다 한 번, 추천을 왜 그렇게 골랐는지 남긴다
            if (DiagnosticLog.enabled && displayFloor != null && displayFloor != lastPackPlanLogFloor && visiblePackIds.isNotEmpty()) {
                lastPackPlanLogFloor = displayFloor
                fun names(ids: Collection<String>) = ids.joinToString(",") { repository.getPackById(it)?.packName ?: it }
                DiagnosticLog.write(this@OverlayCaptureService,
                    "팩 추천 ${displayFloor}층: 루트=[${names(PackSelectPlan.plannedPackIds(activePreset.floors, displayFloor))}]" +
                        " 화면=[${names(visiblePackIds)}] 지나감=[${names(visitedPackIds)}]" +
                        " → 테두리=[${names(plannedPackIds.filter { it in visiblePackIds })}] 이름=${labelText ?: "없음"}")
            }
            withContext(Dispatchers.Main) {
                overlayManager.showPackLabel(labelText)
            }

            // 카드가 날아 들어오는 중에 띄우면 테두리가 엉뚱한 자리에 붙었다가 따라온다.
            // 예전에는 화면이 멈출 때까지 기다렸는데, 멈춘 뒤 다시 보기까지 한 박자
            // 늦어 테두리가 뒤늦게 떴다. 이제는 읽은 글자 중심이 칸 한가운데에
            // 들어왔는지로 가른다. 자리를 잡은 첫 프레임에 바로 뜬다.
            if (matchedSlots.any { it.columnOffset > PACK_COLUMN_SNAP_TOLERANCE }) {
                if (labelText != null) packHighlightActive = true
                return
            }
            // 이름만 떠 있어도 팩 선택을 떠날 때 거둬야 하므로 같은 표시로 다룬다
            packHighlightActive = matchedCenters.isNotEmpty() || labelText != null
            packUnknownStreak = 0
            packStillUnknownStreak = 0
            withContext(Dispatchers.Main) {
                if (matchedCenters.isNotEmpty()) {
                    overlayManager.showPackHighlightFrames(matchedCenters)
                } else {
                    overlayManager.hideAllButPackLabel()
                }
            }
            return
        }

        // 팩 선택을 벗어나면 하이라이트를 거둔다.
        // 판정이 한 번 흔들렸을 뿐인데 거두면 깜빡이므로, UNKNOWN 은 두 번
        // 연달아야 거둔다. 예전에는 UNKNOWN 으로 아예 거두지 않아서, 관측 창을
        // 열면 그 위에 테두리가 그대로 남아 있었다.
        if (packHighlightActive) {
            if (result.screen == ScreenKind.UNKNOWN) {
                packUnknownStreak++
            } else {
                packUnknownStreak = PACK_HIDE_UNKNOWN_STREAK
            }
            // 깜빡임을 막으려고 두 번 연달아야 거두게 해 뒀지만, 그건 화면이
            // 그대로인데 판정만 흔들린 경우에 필요한 것이다. 화면이 방금 바뀌었다면
            // 흔들린 게 아니라 떠난 것이므로 한 번에 거둔다.
            val needStreak = if (frameStill) PACK_HIDE_UNKNOWN_STREAK else 1
            if (result.screen == ScreenKind.UNKNOWN && frameStill) packStillUnknownStreak++
            if (packUnknownStreak >= needStreak) {
                // 이름표까지 거두는 건 다른 화면이 확실히 보였을 때, 또는 멈춘 화면에서
                // 판정이 두 번 연달아 안 됐을 때뿐이다. 카드가 움직이는 중에 한 번
                // 흔들린 것으로 거두면 다음 판정에서 다시 떠 깜빡인다. 테두리는 거둔다.
                val left = result.screen != ScreenKind.UNKNOWN ||
                    packStillUnknownStreak >= PACK_HIDE_UNKNOWN_STREAK
                if (left) {
                    packHighlightActive = false
                    packUnknownStreak = 0
                    packStillUnknownStreak = 0
                    withContext(Dispatchers.Main) {
                        overlayManager.hideAll()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        overlayManager.hideAllButPackLabel()
                    }
                }
            }
        }

        val pack = repository.getPackById(runState.currentPackId)
        // 아이콘 선행 로드는 팩이 바뀔 때만. 예전에는 매 프레임 전체 기프트를 훑었다.
        if (pack != null && pack.packId != prefetchedPackId) {
            prefetchedPackId = pack.packId
            var fetched = false
            for (g in pack.gifts) {
                if (repository.loadGiftIcon(g) == null) {
                    if (repository.loadGiftIconRemoteOrCache(g) != null) fetched = true
                }
            }
            // 새로 받은 아이콘이 있으면 대조용 뱅크를 다시 만들게 한다.
            if (fetched) repository.invalidateIconVectors()
        }
        val targetGiftIds = routeRepository.getTargetGiftIdsForPack(activePreset, pack?.packId, runState.currentFloor)
        if (tracker.overlayAllowed && tracker.hasEnteredFloor) {
            if (stateChanged || forceOverlayRefresh || !overlayManager.isVisible()) {
                forceOverlayRefresh = false
                withContext(Dispatchers.Main) {
                    overlayManager.showOrUpdate(
                        pack,
                        runState.acquiredGiftIds,
                        targetGiftIds = targetGiftIds,
                        showEmptyMessage = false
                    )
                }
            }
        } else if (overlayManager.isVisible() && !overlayManager.isObservedIconsVisible()) {
            // 관측 아이콘도 같은 오버레이 창을 쓴다. 그건 updateObservedIcons 가 거둔다.
            withContext(Dispatchers.Main) {
                overlayManager.hideAll()
            }
        }

        if (stateChanged) {
            updateNotification(
                "${runState.currentFloor ?: "?"}층 · ${pack?.packName ?: "고유에깊 없음"} (보유 ${runState.acquiredGiftIds.size}개)"
            )
        }
    }

    /**
     * 9x8 그레이스케일로 줄여 인접 픽셀 밝기 비교로 64비트 dHash 를 만든다.
     * 기존 24픽셀 시그니처는 너무 거칠어 화염·광원 노이즈에 쉽게 달라졌고,
     * 5프레임 상한 때문에 가만히 있어도 주기적으로 OCR 이 다시 돌았다.
     */
    private fun computeDHash(bmp: Bitmap): Long {
        if (bmp.width < 9 || bmp.height < 8) return 0L
        var scratch = dhashScratch
        if (scratch == null) {
            scratch = Bitmap.createBitmap(9, 8, Bitmap.Config.ARGB_8888)
            dhashScratch = scratch
        }
        Canvas(scratch).drawBitmap(
            bmp,
            Rect(0, 0, bmp.width, bmp.height),
            Rect(0, 0, 9, 8),
            dhashPaint
        )
        val px = IntArray(72)
        scratch.getPixels(px, 0, 9, 0, 0, 9, 8)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val left = px[y * 9 + x] and 0xFF
                val right = px[y * 9 + x + 1] and 0xFF
                if (left > right) hash = hash or (1L shl bit)
                bit++
            }
        }
        return hash
    }

    private fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    private fun stopProjectionResources() {
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        captureHandler?.removeCallbacks(heldImageRunnable)
        synchronized(captureLock) {
            runCatching { heldImage?.close() }
            heldImage = null
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        frameInFlight = false
        capturedContentWidth = 0
        capturedContentHeight = 0
        capturedContentVisible = true
        lastOrientationFixAtMs = 0L
        hasLastDHash = false
        nextForcedAnalyzeAtMs = 0L
        reusableRaw?.recycle()
        reusableRaw = null
        reusableFrame?.recycle()
        reusableFrame = null
        dhashScratch?.recycle()
        dhashScratch = null
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "거던바",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val resetIntent = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayCaptureService::class.java).setAction(ACTION_RESET_RUN),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, OverlayCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val pickIntent = PendingIntent.getService(
            this, 3,
            Intent(this, OverlayCaptureService::class.java).setAction(ACTION_PICK_ROUTE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("거던바 · ${routeLabel()}")
            .setOngoing(true)

        val finished = runFinishedElapsedMs
        when {
            // 판 진행 중: setWhen 에 시작 시각을 주고 크로노미터를 켜면 시스템이
            // 알림 안에서 직접 초를 센다. 앱이 1초마다 알림을 다시 쏠 필요가 없다.
            finished == null && runStartedAtMs != 0L -> {
                val elapsed = SystemClock.elapsedRealtime() - runStartedAtMs
                builder.setWhen(System.currentTimeMillis() - elapsed)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setContentText(statusText)
            }
            // 판 종료: 초 세기를 멈추고 최종 기록을 본문 앞에 남긴다
            finished != null -> {
                builder.setShowWhen(false)
                    .setUsesChronometer(false)
                    .setContentText("기록 ${RunRecord.formatTotal(finished)} · $statusText")
            }
            else -> {
                builder.setShowWhen(false)
                    .setUsesChronometer(false)
                    .setContentText(statusText)
            }
        }

        if (routePickerOpen) {
            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomBigContentView(buildRoutePickerViews())
        }

        return builder
            .addAction(0, "새 판 초기화", resetIntent)
            .addAction(0, if (routePickerOpen) "목록 닫기" else "루트 전환", pickIntent)
            .addAction(0, "종료", stopIntent)
            .build()
    }

    /**
     * 알림 안에 깔 루트 목록.
     *
     * 줄마다 이 서비스로 바로 가는 인텐트를 달아 둔다. 액티비티를 띄우지 않으므로
     * 알림에서 골라도 게임이 뒤로 밀리지 않는다. 층이 하나도 안 짜인 슬롯은
     * 고를 수 없으니 빼고, 지금 쓰는 루트는 앞에 표시를 둔다.
     */
    private fun buildRoutePickerViews(): RemoteViews {
        val views = RemoteViews(packageName, R.layout.notif_route_picker)
        views.removeAllViews(R.id.routeRows)

        val filled = routeRepository.loadStore().slots.filter { it.floors.isNotEmpty() }
        if (filled.isEmpty()) {
            val row = RemoteViews(packageName, R.layout.notif_route_row)
            row.setTextViewText(R.id.routeRowText, "설정된 루트 없음")
            views.addView(R.id.routeRows, row)
            views.setTextViewText(R.id.routePickerHint, "루트 선택")
            return views
        }

        for (preset in filled.take(ROUTE_PICKER_MAX_ROWS)) {
            val name = preset.name.ifBlank { "슬롯 ${preset.slotIndex + 1}" }
            val mark = if (preset.slotIndex == activePreset.slotIndex) "✓  " else "    "
            val row = RemoteViews(packageName, R.layout.notif_route_row)
            row.setTextViewText(R.id.routeRowText, "$mark$name  ·  ${preset.floors.size}층")
            row.setOnClickPendingIntent(
                R.id.routeRowText,
                PendingIntent.getService(
                    this,
                    ROUTE_PICK_REQUEST_BASE + preset.slotIndex,
                    Intent(this, OverlayCaptureService::class.java)
                        .setAction(ACTION_SELECT_ROUTE)
                        .putExtra(EXTRA_SLOT_INDEX, preset.slotIndex),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            views.addView(R.id.routeRows, row)
        }

        val hidden = filled.size - ROUTE_PICKER_MAX_ROWS
        views.setTextViewText(
            R.id.routePickerHint,
            if (hidden > 0) "루트 선택 · 아래 ${hidden}개는 앱에서" else "루트 선택"
        )
        return views
    }

    /** 이름이 비어 있으면 슬롯 번호로 부른다. 메인 화면 표기와 같다. */
    private fun routeLabel(): String =
        activePreset.name.ifBlank { "슬롯 ${activePreset.slotIndex + 1}" }

    /**
     * 덱 편성 화면을 보고 있는 동안 카드 그림을 떠 둔다.
     *
     * 확인을 누르기를 기다리지 않는다. 화면이 멈출 때마다 다시 떠서 마지막으로 본
     * 편성이 남는다. 받을지는 [DeckGridChoice] 가 정한다.
     */
    private fun keepDeckGrid(frame: Bitmap, frameStill: Boolean) {
        // 덱 편성 위에 확인창이 겹쳐도 왼쪽 '편성' 머리글은 그대로 보여서
        // 같은 화면으로 읽힌다. 가운데가 밝은 판으로 덮였는지로 가린다.
        val luma = analyzer.centerPanelLuma(frame)
        when (DeckGridChoice.decide(luma, frameStill, pendingDeckGrid != null, pendingDeckStill)) {
            DeckGridChoice.Verdict.SKIP_DIALOG -> {
                if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 확인창(밝기 $luma)")
                return
            }
            DeckGridChoice.Verdict.SKIP_MOVING -> {
                if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 움직이는 중(밝기 $luma)")
                return
            }
            DeckGridChoice.Verdict.TAKE -> Unit
        }
        val grid = analyzer.cropDeckGrid(frame)
        if (grid == null) {
            if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 카드 자리를 못 잡음")
            return
        }
        pendingDeckGrid?.recycle()
        pendingDeckGrid = grid
        pendingDeckStill = frameStill
        if (BuildConfig.DEBUG) {
            DiagnosticLog.write(
                this, "덱 그림 간직: 밝기 $luma, 멈춤=${if (frameStill) "y" else "n"}, ${grid.width}x${grid.height}"
            )
        }
    }

    /** 1층 지도가 뜨기 전에 끝난 판이면 그 기록을 지운다. */
    private fun dropRecordIfNoMap() {
        val record = activeRecord ?: return
        if (record.mapSeen != false) return
        runCatching { recordRepository.delete(record.id) }
        if (BuildConfig.DEBUG) DiagnosticLog.write(this, "기록 지움: 1층 지도 전에 끝남 (${record.title})")
    }

    /** 판이 시작될 때 떠 둔 덱 그림을 기록에 붙인다. */
    private fun attachPendingDeckGrid() {
        val record = activeRecord ?: return
        val grid = pendingDeckGrid ?: return
        val name = runCatching { recordRepository.savePartyImage(record.id, grid) }.getOrNull()
        grid.recycle()
        pendingDeckGrid = null
        pendingDeckStill = false
        if (BuildConfig.DEBUG) {
            DiagnosticLog.write(this, "덱 그림 기록에 붙임: ${name ?: "저장 실패"}")
        }
        if (name == null) return
        val updated = record.copy(partyImage = name, partyGrid = true)
        activeRecord = updated
        runCatching { recordRepository.save(updated) }
    }

    private fun capturePartyBarOnce(frame: Bitmap, safeLeft: Int, safeRight: Int) {
        val record = activeRecord ?: return
        if (record.partyImage != null) return
        val crop = analyzer.cropPartyBar(frame, safeLeft, safeRight) ?: return
        val name = runCatching { recordRepository.savePartyImage(record.id, crop) }.getOrNull()
        crop.recycle()
        if (name == null) return
        val updated = record.copy(partyImage = name)
        activeRecord = updated
        runCatching { recordRepository.save(updated) }
    }

    /**
     * 진행 중인 기록에 현재 층의 팩과 새로 먹은 기프트를 합쳐 저장한다.
     * 층을 아직 모르면 적을 자리가 없으므로 건너뛴다.
     */
    /** 고른 루트가 난이도를 들고 있으면 그것을 쓴다. 없으면 추론에 맡긴다. */
    /** 화면이 확 바뀌기 시작한 때(직전 프레임은 멈춰 있었다). 팝업이 열리기 시작한 때로 본다. */
    private var changeStartedAtMs = 0L
    private var lastFrameWasStill = true
    /** 이번 획득 팝업을 처음 팝업으로 알아본 때 */
    private var acquireSeenAtMs = 0L

    /**
     * 획득까지 걸린 시간을 진단 로그에 남긴다(디버그 빌드).
     * '화면 변화 → 확정' 이 사용자가 느끼는 지연, '팝업 판정 → 확정' 은 이름을 읽는 데 든 시간이다.
     */
    private fun noteAcquireTiming(result: ScreenAnalyzer.DetectionResult, update: RunTracker.Update) {
        val now = SystemClock.elapsedRealtime()
        if (result.screen == ScreenKind.GIFT_ACQUIRE && acquireSeenAtMs == 0L) acquireSeenAtMs = now
        if (update.newGiftIds.isNotEmpty() && BuildConfig.DEBUG) {
            val fromChange = if (changeStartedAtMs > 0L) "${now - changeStartedAtMs}ms" else "?"
            val fromSeen = if (acquireSeenAtMs > 0L) "${now - acquireSeenAtMs}ms" else "?"
            DiagnosticLog.write(
                this,
                "획득 확정 시간: 화면 변화→확정 $fromChange, 팝업 판정→확정 $fromSeen" +
                    (if (update.newGiftIds.any { it in result.exactGiftIds }) " (한 번에 확정)" else " (두 번 읽기·닫힐 때)")
            )
        }
        if (result.screen != ScreenKind.GIFT_ACQUIRE) acquireSeenAtMs = 0L
    }

    /** 지금 루트에서 RunTracker 판정에 쓰는 것만 */
    /**
     * 시작할 때 이어하기로 고른 기록을 준비한다. 그 기록의 루트를 고르고, 보유 기프트를
     * 되살리고, 첫 던전 지도에서 맞는 판인지 확인될 때까지 기록에는 적지 않는다.
     */
    private fun prepareResume(recordId: String?) {
        resumeCandidate = null
        val rec = recordId?.let { runCatching { recordRepository.findById(it) }.getOrNull() } ?: return
        val lastFloor = rec.lastFloor() ?: return
        val store = routeRepository.loadStore()
        store.slots.firstOrNull { it.name.isNotBlank() && it.name == rec.routeName }?.let { slot ->
            if (slot.slotIndex != store.selectedSlotIndex) routeRepository.setSelectedSlotIndex(slot.slotIndex)
            activePreset = slot
        }
        activeRecord = null
        runStartedAtMs = 0L
        runTimerPending = false
        runFinishedElapsedMs = null
        val owned = rec.floors.flatMap { it.giftIds }.toSet() + currentPlan().observedPackGiftIds
        val lastPackId = rec.floors.firstOrNull { it.floor == lastFloor }?.packId
        tracker.resume(owned, lastFloor, lastPackId)
        resumeCandidate = rec
        DiagnosticLog.write(this, "이어하기 대기: ${rec.title} (${lastFloor}층까지, 기프트 ${owned.size}개)")
    }

    private fun currentPlan(): RunTracker.Plan = RunTracker.Plan(
        floorPacks = activePreset.floors.groupBy { it.floor }.mapValues { (_, v) -> v.first().packId },
        hasObservedGifts = activePreset.observedGifts.isNotEmpty(),
        observedPackGiftIds = activePreset.observedGifts
            .mapNotNull { repository.getObservationGift(it)?.packGiftId }.toSet(),
        difficulty = when (activePreset.difficulty) {
            "normal" -> Difficulty.NORMAL
            "hard" -> Difficulty.HARD
            else -> Difficulty.UNKNOWN
        }
    )

    /**
     * 관측 화면에서 루트에서 고른 관측 기프트를 평소 오버레이 자리에 띄우고,
     * 1층 테마팩 선택 화면이 나올 때까지 둔다. 그 사이 로딩이나 획득 팝업에서는
     * 지우지 않는다.
     *
     * 시간 제한은 두지 않는다. 오버레이를 끄거나 캡처를 멈추면 hideAll 이
     * 함께 거둔다.
     */
    private suspend fun updateObservedIcons(screen: ScreenKind) {
        val observed = activePreset.observedGifts
        if (screen == ScreenKind.START_OBSERVE && observed.isNotEmpty()) {
            if (overlayManager.isObservedIconsShowing(observed)) return
            // 평소 오버레이는 기기에 있는 아이콘만 그리므로 없는 것은 먼저 받아 둔다.
            val gifts = withContext(Dispatchers.IO) {
                observed.mapNotNull { id -> repository.getObservationGift(id)?.asGiftData() }
                    .onEach { repository.loadGiftIconRemoteOrCache(it) }
            }
            withContext(Dispatchers.Main) { overlayManager.showObservedIcons(observed, gifts) }
            return
        }
        if (!overlayManager.isObservedIconsVisible()) return
        val done = screen == ScreenKind.PACK_SELECT ||
            screen == ScreenKind.RUN_CLEAR ||
            // 띄운 뒤 루트를 바꿨다
            !overlayManager.isObservedIconsShowing(observed)
        if (done) withContext(Dispatchers.Main) { overlayManager.hideObservedIcons() }
    }

    /**
     * 상점이면 수감자 초상화 위에 루트의 1·2·3스킬 목표 갯수를 띄운다.
     * 상점을 벗어난 것으로 인식되면 거두고, 판정 실패(UNKNOWN)는 두 번 이어질 때 거둔다.
     */
    private suspend fun updateSkillCounts(screen: ScreenKind) {
        val counts = (0 until Sinners.COUNT).map { activePreset.skillCountsOf(it) }
        // 상점은 던전 안에만 있다. 판 시작 전 화면이 상점으로 잘못 잡혀도 띄우지 않는다.
        val inDungeon = runState.currentFloor != null || runState.currentPackId != null
        if (screen == ScreenKind.SHOP_OR_REST && inDungeon && counts.any { it != null }) {
            skillMissStreak = 0
            if (overlayManager.isSkillCountsShowing(counts)) return
            withContext(Dispatchers.Main) { overlayManager.showSkillCounts(counts) }
            return
        }
        if (!overlayManager.isSkillCountsVisible()) return
        if (screen == ScreenKind.UNKNOWN && ++skillMissStreak < SKILL_HIDE_STREAK) return
        skillMissStreak = 0
        withContext(Dispatchers.Main) { overlayManager.hideSkillCounts() }
    }

    /** 기록에 남길 기프트 경로: "11:42:03 보유 목록", "11:40:10 획득 팝업 · 픽셀 이름(전체)·확정" */
    private fun giftSource(result: ScreenAnalyzer.DetectionResult): String {
        val label = when (result.screen) {
            ScreenKind.GIFT_ACQUIRE -> "획득 팝업"
            ScreenKind.OWNED_LIST -> "보유 목록"
            ScreenKind.START_OBSERVE -> "시작 관측"
            ScreenKind.EVENT_SCENE -> "이벤트"
            else -> result.screen.name
        }
        val via = if (result.screen == ScreenKind.GIFT_ACQUIRE)
            Regex("\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)").find(result.debugSummary)?.groupValues?.get(1) else null
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date())
        return if (via.isNullOrBlank()) "$time $label" else "$time $label · $via"
    }

    private fun recordFloorProgress(
        newGiftIds: Collection<String>,
        atFloor: Int?,
        atPackId: String?,
        source: String? = null
    ) {
        val record = activeRecord ?: return
        val floor = atFloor ?: return
        val elapsed = if (runStartedAtMs != 0L) {
            SystemClock.elapsedRealtime() - runStartedAtMs
        } else {
            record.elapsedMs
        }
        // 마지막 안전망. 그 층에 나올 수 없는 팩이면 기록에 적지 않는다.
        // 층을 모르는 프레임에서 읽힌 팩이 엉뚱한 층에 박히는 것을 막는다.
        val packIdForFloor = atPackId?.takeIf { id ->
            val pack = repository.getPackById(id)
            pack == null || repository.canAppearOn(pack, floor, runDifficulty)
        }
        // 어느 층에 적을지는 GiftPlacement 가 정한다(여러 팩에 든 기프트, 이전 층 것).
        var updated = record
        val placed = GiftPlacement.place(
            record.floors, floor, packIdForFloor, newGiftIds, repository::getPackIdsOfGift,
            neverDrop = repository::isHiddenPackGift
        )
        val dropped = newGiftIds.filterNot { id -> placed.values.any { id in it } }
        if (dropped.isNotEmpty()) {
            DiagnosticLog.write(this, "기록 안 함(이번 판 팩에서 못 얻는 고유 기프트): $dropped (${floor}층)")
            // 기록에서 뺀 것은 보유 체크도 푼다. 남겨 두면 나중에 그 팩에 들어갔을 때 먹지도
            // 않은 기프트가 체크돼 보였다(제보 12/21: 3층에서 버린 '담요' 가 4층 오픈런에서 체크).
            dropped.forEach { tracker.removeGift(it) }
            forceOverlayRefresh = true
        }
        for ((f, ids) in placed) {
            if (f != floor) updated = recordRepository.mergeFloor(updated, f, null, ids, source = source)
        }
        val hereGiftIds = placed[floor].orEmpty()
        updated = recordRepository
            .mergeFloor(updated, floor, packIdForFloor, hereGiftIds, elapsed, source)
            .copy(elapsedMs = elapsed)
        activeRecord = updated
        lastRecordTouchAtMs = SystemClock.elapsedRealtime()
        runCatching { recordRepository.save(updated) }
    }

    /**
     * 층도 기프트도 안 바뀐 채 오래 플레이하면(긴 전투 등) 기록의 경과 시간이
     * 멈춰 버린다. 중도 포기 시 보여 줄 '마지막으로 측정된 시간'이 너무 옛날이
     * 되지 않도록 30초에 한 번 시간만 갱신한다.
     */
    private fun touchRecordElapsed() {
        val record = activeRecord ?: return
        if (runStartedAtMs == 0L || runFinishedElapsedMs != null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecordTouchAtMs < RECORD_TOUCH_INTERVAL_MS) return
        lastRecordTouchAtMs = now
        val updated = record.copy(elapsedMs = now - runStartedAtMs)
        activeRecord = updated
        runCatching { recordRepository.save(updated) }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateNotification(statusText: String) {
        lastStatusText = statusText
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification(statusText))
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        serviceScope.cancel()
        dropRecordIfNoMap()
        runCatching { analyzer.close() }
        overlayManager.hideAll()
        stopProjectionResources()
        if (keepStandbyNotification) {
            showStandbyNotification(this)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
