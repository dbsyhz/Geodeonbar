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

        @Volatile
        var isServiceRunning: Boolean = false

        private const val CHANNEL_ID = "limbus_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val TAG = "GeodeonbarOcr"

        /** 프레임 콜백 스로틀. 화면이 바뀌면 이 간격 안에서 바로 처리된다(기존 폴링 400ms 대기 제거). */
        private const val MIN_FRAME_INTERVAL_MS = 200L

        /** 어느 화면인지 못 알아본 프레임이 이만큼 연속되면 그때만 숨긴다. */
        /** 기록의 경과 시간만 갱신하는 최소 간격 */
        private const val RECORD_TOUCH_INTERVAL_MS = 30_000L

        private const val UNKNOWN_HIDE_STREAK = 8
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

        private const val DECK_DIALOG_LUMA = 90

        /** 덱을 바꿔 밝기가 조금 움직이는 정도는 받아 준다. */
        private const val DECK_LUMA_SLACK = 12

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
        private const val ACQUIRE_VOTES_NEEDED = 2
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

    /** 판이 끝났을 때의 최종 경과 시간. null 이면 아직 진행 중이다. */
    private var runFinishedElapsedMs: Long? = null

    /** 진행 중인 판의 기록. 1층 진입에서 만들어지고 판이 도는 동안 덮어쓴다. */
    private var activeRecord: RunRecord? = null

    /** 덱 편성 화면에서 떠 둔 카드 그림. 판이 시작되면 기록에 붙이고 비운다. */
    private var pendingDeckGrid: Bitmap? = null

    /** 지금 들고 있는 덱 그림의 가운데 밝기. 확인창이 겹친 프레임을 가려낸다. */
    private var pendingDeckLuma = -1

    /** 지금 들고 있는 덱 그림을 뜬 원본 프레임의 가로 크기. */
    private var pendingDeckSrcWidth = 0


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
    @Volatile
    private var frameInFlight = false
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

    private var runState = RunState()
    private var skillMissStreak = 0

    // 화면 상태는 '확신한 전환'에서만 바뀐다. 판정 실패(UNKNOWN)로는 바뀌지 않으므로 깜빡이지 않는다.
    private var overlayAllowed = false
    private var unknownStreak = 0
    private var packHighlightActive = false

    /** 팩 하이라이트가 떠 있는 동안 판정이 연달아 실패한 횟수 */
    private var packUnknownStreak = 0
    private var prefetchedPackId: String? = null

    /**
     * 획득 팝업이 떠 있는 동안 모은 후보와 그 표. 팝업 하나를 다섯에서 여덟
     * 번쯤 보는데 예전에는 처음 걸린 하나를 그대로 확정했다. 그래서 한 프레임
     * 짜리 오독이 그대로 기록에 남았다. 두 번 본 것은 바로 받고, 한 번뿐인
     * 것은 팝업이 닫힐 때 가장 표가 많은 하나만 받는다.
     */
    private val acquireVotes = LinkedHashMap<String, Int>()
    private var acquireCommitted = false

    /**
     * 이번 판의 난이도. 노말과 하드는 층마다 나올 수 있는 팩이 달라서,
     * 이걸 알면 후보가 크게 줄어든다(3층이면 45 개에서 14 개로).
     *
     * 따로 읽지 않고 지나온 (층, 팩) 으로 가린다. 한쪽에서만 나올 수 있는
     * 조합을 보면 그쪽에 표를 준다. 6 층 위는 하드에만 있으므로 그것만으로
     * 정해진다. 한 번 정해지면 판이 끝날 때까지 유지한다.
     */
    private var runDifficulty = Difficulty.UNKNOWN
    private var normalVotes = 0
    private var hardVotes = 0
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
                    overlayAllowed = false
                    unknownStreak = 0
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



            ACTION_RESET_RUN -> {
                runState = RunState()
                overlayAllowed = false
                unknownStreak = 0
                packHighlightActive = false
                prefetchedPackId = null
                acquireVotes.clear()
                acquireCommitted = false
                runDifficulty = Difficulty.UNKNOWN
                normalVotes = 0
                hardVotes = 0
                hasLastDHash = false
                nextForcedAnalyzeAtMs = 0L
                lastDebugSummary = ""
                overlayManager.hideAll()
                runStartedAtMs = 0L
                runFinishedElapsedMs = null
                // 진행 중이던 기록은 지우지 않는다. 마지막으로 측정된 시간까지
                // 남은 '중도 포기한 판'으로 기록 탭에 남는다.
                activeRecord = null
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
                acquireVotes.clear()
                acquireCommitted = false
                runDifficulty = Difficulty.UNKNOWN
                normalVotes = 0
                hardVotes = 0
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
        if (frameInFlight || now - lastProcessedAtMs < MIN_FRAME_INTERVAL_MS) {
            // 버퍼를 비우지 않으면 VirtualDisplay 가 프레임 생산을 멈춘다.
            image.close()
            return@OnImageAvailableListener
        }
        val frame = try {
            copyImageToReusableBitmap(image)
        } finally {
            image.close()
        } ?: return@OnImageAvailableListener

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
            val newReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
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

        // 테두리가 떠 있는데 화면이 확 바뀌었으면 팩을 고르고 떠난 것이다.
        // 글자를 읽어 확인할 때까지 기다리면 한 박자 늦게 사라지므로 먼저 거둔다.
        // 아직 팩 선택이었다면 바로 다음 판정에서 같은 자리에 다시 뜬다.
        if (packHighlightActive && hashDistance >= PACK_LEAVE_DHASH_JUMP) {
            withContext(Dispatchers.Main) {
                overlayManager.hidePackHighlights()
            }
        }

        if (frameStill && now < nextForcedAnalyzeAtMs) {
            return
        }
        lastDHash = hash
        hasLastDHash = true

        val alreadyInDungeon = runState.currentFloor != null ||
            runState.currentPackId != null ||
            runState.acquiredGiftIds.isNotEmpty()
        val result = analyzer.analyzeFrame(
            bitmap, scaledSafeLeft, scaledSafeRight,
            skipObsCheck = alreadyInDungeon,
            currentPackId = runState.currentPackId,
            currentFloor = runState.currentFloor,
            difficulty = runDifficulty
        )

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
        updateDifficulty()

        // 판정이 상태에 어떻게 반영됐는지까지 남긴다. 읽은 값과 그 결과로
        // 바뀐 층·팩을 나란히 봐야 "잘못 읽었다"와 "읽은 값이 상태에 잘못
        // 들어갔다"를 가를 수 있다. 그래서 applyDetection 뒤에 적는다.
        if (BuildConfig.DEBUG) {
            val pack = repository.getPackById(runState.currentPackId)
            DiagnosticLog.write(
                this,
                "${result.screen} 멈춤=${if (frameStill) "y" else "n"} 차이=$hashDistance" +
                    " | 읽음: ${result.debugSummary}" +
                    " | 상태: ${runState.currentFloor ?: "?"}층 ${pack?.packName ?: "팩없음"}" +
                " ${when (runDifficulty) {
                    Difficulty.NORMAL -> "노말"
                    Difficulty.HARD -> "하드"
                    Difficulty.UNKNOWN -> "난이도?($normalVotes/$hardVotes)"
                }}" +
                    " 보유${runState.acquiredGiftIds.size}"
            )
        }

        // 덱 편성 화면에서는 카드 그림을 떠 둔다. 하단 인격 바(칸당 53x48)보다
        // 네 배 크다. 아직 판이 시작되지 않았으므로 들고 있다가 시작할 때 붙인다.
        if (result.screen == ScreenKind.DECK_SELECT) {
            keepDeckGrid(bitmap)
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
    private suspend fun applyDetection(
        result: ScreenAnalyzer.DetectionResult,
        frameStill: Boolean = true
    ) {
        if (result.screen == ScreenKind.RUN_CLEAR) {
            val hadRunData = runState.currentFloor != null ||
                runState.currentPackId != null ||
                runState.acquiredGiftIds.isNotEmpty()
            runState = RunState()
            overlayAllowed = false
            unknownStreak = 0
            packHighlightActive = false
            prefetchedPackId = null
            acquireVotes.clear()
            acquireCommitted = false
            runDifficulty = Difficulty.UNKNOWN
            normalVotes = 0
            hardVotes = 0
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
            activeRecord = null
            if (hadRunData) {
                updateNotification("탐사 종료")
            }
            return
        }

        updateObservedIcons(result.screen)
        updateSkillCounts(result.screen)

        var stateChanged = false

        touchRecordElapsed()

        // 획득 팝업에서 나온 후보는 바로 받지 않고 표를 센다. 보유 목록
        // 동기화처럼 다른 화면에서 온 것은 지금까지대로 바로 받는다.
        val fromAcquirePopup = result.screen == ScreenKind.GIFT_ACQUIRE
        var acceptedIds: Collection<String> = result.newlyAcquiredGiftIds
        // 루트에 관측 기프트를 정해 뒀으면 판 시작에 이미 보유로 넣었다.
        // 관측 결과 창을 다시 읽으면 오독만 더해지므로 버린다.
        if (result.screen == ScreenKind.START_OBSERVE && activePreset.observedGifts.isNotEmpty()) {
            acceptedIds = emptyList()
        }
        if (fromAcquirePopup) {
            acceptedIds = emptyList()
            for (id in result.newlyAcquiredGiftIds) {
                val votes = (acquireVotes[id] ?: 0) + 1
                acquireVotes[id] = votes
                if (votes >= ACQUIRE_VOTES_NEEDED) {
                    acceptedIds = acceptedIds + id
                    acquireCommitted = true
                }
            }
        } else if (acquireVotes.isNotEmpty()) {
            // 팝업이 닫혔다. 두 번 못 본 채 끝났으면 가장 표가 많은 하나를 받는다.
            if (!acquireCommitted) {
                acquireVotes.maxByOrNull { it.value }?.let {
                    acceptedIds = result.newlyAcquiredGiftIds + it.key
                }
            }
            acquireVotes.clear()
            acquireCommitted = false
            runDifficulty = Difficulty.UNKNOWN
            normalVotes = 0
            hardVotes = 0
        }

        if (acceptedIds.isNotEmpty()) {
            // 이번에 처음 본 것만 추려 낸다. 보유 목록 동기화는 지금까지 모은
            // 기프트를 통째로 돌려주는데, 예전에는 그 중 하나만 새것이어도
            // 전부를 지금 층에 적었다. 그래서 2층에서 먹은 것이 3층 칸에
            // 다시 나타났다.
            val fresh = acceptedIds.filterNot { it in runState.acquiredGiftIds }
            if (BuildConfig.DEBUG && fresh.isNotEmpty()) {
                val names = fresh.mapNotNull { id -> repository.getAllPacks()
                    .firstNotNullOfOrNull { p -> p.gifts.firstOrNull { it.id == id }?.name } }
                DiagnosticLog.write(this, "기프트 추가: ${names.joinToString(", ")}" +
                    " (${result.screen}, ${runState.currentFloor ?: "?"}층)")
            }
            if (fresh.isNotEmpty()) {
                runState = runState.copy(acquiredGiftIds = runState.acquiredGiftIds + fresh)
                stateChanged = true
                recordFloorProgress(fresh)
            }
        }

        when (result.screen) {
            // 표시해야 하는 화면
            ScreenKind.DUNGEON_MAP, ScreenKind.SHOP_OR_REST, ScreenKind.REWARD_SELECT -> {
                overlayAllowed = true
                unknownStreak = 0
            }
            // 확실히 숨겨야 하는 화면
            ScreenKind.PACK_SELECT,
            ScreenKind.START_OBSERVE,
            ScreenKind.BATTLE_SETUP,
            ScreenKind.DECK_SELECT -> {
                overlayAllowed = false
                unknownStreak = 0
            }
            // 노드 '입장' 패널은 던전 맵 위에 오른쪽으로 겹쳐 뜨고, 오버레이는 좌측 벽에
            // 붙으므로 서로 가리지 않는다. 예전에는 여기서 가시성을 꺼버렸는데,
            // 맵(켜짐) -> 입장(꺼짐) -> 상점 순서에서 상점 인식이 한 번 실패하면
            // UNKNOWN 은 상태를 바꾸지 않으므로 오버레이가 영영 돌아오지 않았다.
            // 그래서 여기서는 상태를 유지한다. 전투로 들어간 경우는 UNKNOWN 이
            // UNKNOWN_HIDE_STREAK 만큼 쌓이면 꺼진다.
            ScreenKind.NODE_ENTER,
            // 이벤트·선택지·전투·로딩 화면도 가시성을 건드리지 않는다. 화면 종류는
            // 그대로 가려 두어(UNKNOWN 이 쌓여 꺼지는 일을 막는다) 앞 화면의 상태를 잇는다.
            ScreenKind.EVENT_SCENE, ScreenKind.COMBAT, ScreenKind.LOADING,
            // 획득 팝업·보유 목록도 맵 위에 겹쳐 뜨는 것이므로 가시성을 건드리지 않는다
            ScreenKind.GIFT_ACQUIRE, ScreenKind.OWNED_LIST -> {
                unknownStreak = 0
            }
            ScreenKind.UNKNOWN -> {
                unknownStreak++
                if (unknownStreak >= UNKNOWN_HIDE_STREAK) {
                    overlayAllowed = false
                }
            }
            ScreenKind.RUN_CLEAR -> Unit
        }

        if (result.screen == ScreenKind.DUNGEON_MAP) {
            // 팩 이름 OCR 이 실패한 프레임에서 이미 알던 팩을 null 로 덮어쓰면
            // pack 이 null -> 기프트 목록이 비어 showOrUpdate 가 오버레이를 숨긴다.
            // 2층 이상에서는 직전 층의 팩이 남아 증상이 가려지지만, 1층은 테마팩 선택
            // 화면에서 상태를 비우고 시작하므로 되돌릴 값이 없어 끝까지 안 뜬다.
            //
            // 다만 층이 바뀌었다면 이야기가 다르다. 직전 층의 팩은 더 이상
            // 맞는 값이 아닌데, 그대로 끌고 가면 새 층 기록에 그 팩이 박힌다.
            // 5층과 6층이 똑같은 팩으로 남던 원인이다. 층이 넘어가면 비워 두고,
            // 그 층의 팩을 실제로 읽었을 때 채운다.
            // 층은 1 에서 15 로만 간다. 뒤로 가는 읽기는 오독이므로 버린다.
            // 판을 새로 시작할 때는 1 층 팩 선택에서 상태를 비우므로 막히지 않는다.
            val readFloor = result.detectedFloor?.takeIf { f ->
                val cur = runState.currentFloor
                cur == null || f >= cur
            }
            val floorChanged = readFloor != null &&
                runState.currentFloor != null &&
                readFloor != runState.currentFloor
            // 층은 알겠는데 팩을 못 읽었으면, 짜 둔 루트의 그 층 팩을 잠정값으로
            // 쓴다. 계획대로 안 갔을 수 있으니 확정이 아니라, 실제로 읽히면
            // 그쪽이 덮어쓴다.
            val plannedPackId = (readFloor ?: runState.currentFloor)?.let { f ->
                activePreset.floors.firstOrNull { it.floor == f }?.packId
            }
            val newPackId = result.detectedPackId
                ?: (if (floorChanged) null else runState.currentPackId)
                ?: plannedPackId
            if (newPackId != runState.currentPackId ||
                (readFloor != null && readFloor != runState.currentFloor)
            ) {
                runState = runState.copy(
                    currentFloor = readFloor ?: runState.currentFloor,
                    currentPackId = newPackId
                )
                stateChanged = true
                recordFloorProgress(emptySet())
            }
        }

        // 테마팩 선택 화면: 오버레이 대신 계획한 팩에 황금 테두리를 띄운다
        if (result.screen == ScreenKind.PACK_SELECT) {
            val displayFloor = result.detectedFloor ?: runState.currentFloor?.let { (it + 1).coerceAtMost(15) }
            if (displayFloor == 1) {
                runState = runState.copy(currentFloor = null, currentPackId = null)
                // 1층 테마팩 선택이 한 판의 시작점이다.
                // 이 화면은 머무는 동안 매 프레임 잡히므로, 이미 재고 있으면 건드리지 않는다.
                if (runStartedAtMs == 0L || runFinishedElapsedMs != null) {
                    runStartedAtMs = SystemClock.elapsedRealtime()
                    runFinishedElapsedMs = null
                    lastRecordTouchAtMs = 0L
                    activeRecord = runCatching {
                        recordRepository.startRun(activePreset.name, activePreset.observedGifts)
                    }.getOrNull()
                    // 관측으로 가져간 기프트 중 테마팩 기프트는 처음부터 보유로 친다.
                    // 그 팩이 나오면 오버레이에 이미 가진 것으로 뜬다.
                    val observedPackGifts = activePreset.observedGifts
                        .mapNotNull { repository.getObservationGift(it)?.packGiftId }
                    if (observedPackGifts.isNotEmpty()) {
                        runState = runState.copy(
                            acquiredGiftIds = runState.acquiredGiftIds + observedPackGifts
                        )
                    }
                    if (BuildConfig.DEBUG && activePreset.observedGifts.isNotEmpty()) {
                        val names = activePreset.observedGifts
                            .map { repository.getObservationGift(it)?.name ?: it }
                        DiagnosticLog.write(this@OverlayCaptureService,
                            "관측 기프트 ${names.joinToString(", ")} (팩 기프트 ${observedPackGifts.size}개 보유로)")
                    }
                    attachPendingDeckGrid()
                    updateNotification("1층 진입")
                }
            }
            val plannedPackIds: Set<String> = when (displayFloor) {
                in 1..4 -> activePreset.floors.filter { it.floor == displayFloor }.map { it.packId }.toSet()
                in 5..10 -> activePreset.floors.filter { it.floor in 5..10 }.map { it.packId }.toSet()
                in 11..15 -> activePreset.floors.filter { it.floor in 11..15 }.map { it.packId }.toSet()
                else -> emptySet()
            }
            val matchedSlots = result.visiblePackSlots.filter { it.packId in plannedPackIds }
            val matchedCenters = matchedSlots.map { it.centerXRatio }

            // 카드가 날아 들어오는 중에 띄우면 테두리가 엉뚱한 자리에 붙었다가 따라온다.
            // 예전에는 화면이 멈출 때까지 기다렸는데, 멈춘 뒤 다시 보기까지 한 박자
            // 늦어 테두리가 뒤늦게 떴다. 이제는 읽은 글자 중심이 칸 한가운데에
            // 들어왔는지로 가른다. 자리를 잡은 첫 프레임에 바로 뜬다.
            if (matchedSlots.any { it.columnOffset > PACK_COLUMN_SNAP_TOLERANCE }) {
                return
            }
            packHighlightActive = matchedCenters.isNotEmpty()
            packUnknownStreak = 0
            withContext(Dispatchers.Main) {
                if (matchedCenters.isNotEmpty()) {
                    overlayManager.showPackHighlightFrames(matchedCenters)
                } else {
                    overlayManager.hideAll()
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
            if (packUnknownStreak >= needStreak) {
                packHighlightActive = false
                packUnknownStreak = 0
                withContext(Dispatchers.Main) {
                    overlayManager.hideAll()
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
        val hasEnteredFloor = runState.currentFloor != null || runState.currentPackId != null

        if (overlayAllowed && hasEnteredFloor) {
            if (stateChanged || !overlayManager.isVisible()) {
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
                    .setContentText("기록 ${formatElapsed(finished)} · $statusText")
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
     * 확인을 누르기를 기다리지 않는다. 화면이 뜬 그 순간부터 들고 있다가
     * 그림이 바뀌면 다시 뜬다. 덱을 바꾸면 마지막 편성이 남고, 확인창이
     * 겹친 프레임은 받지 않는다.
     */
    private fun keepDeckGrid(frame: Bitmap) {
        // 덱 편성 위에 확인창이 겹쳐도 왼쪽 '편성' 머리글은 그대로 보여서
        // 같은 화면으로 읽힌다. 그 프레임을 뜨면 카드 자리에 창이 들어앉는다.
        // 가운데가 밝은 판으로 덮였는지로 가린다.
        val luma = analyzer.centerPanelLuma(frame)
        // 확인창이 덮인 프레임만 걷어낸다. 실측으로 덱 화면은 40 언저리,
        // 확인창이 덮이면 140 언저리였다.
        if (luma > DECK_DIALOG_LUMA) {
            if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 확인창(밝기 $luma)")
            return
        }
        // 가장 어두운 프레임을 고르던 것을 뒤집는다. 덱 화면은 어두운 데서
        // 밝아지며 들어오는데, 그러면 맨 처음 까만 프레임이 기준으로 박혀
        // 뒤따르는 멀쩡한 프레임이 전부 밀려났다. 확인창만 아니라면 밝은
        // 쪽이 다 그려진 쪽이므로 그쪽을 고른다.
        val sharper = pendingDeckGrid == null || frame.width > pendingDeckSrcWidth
        if (!sharper && luma + DECK_LUMA_SLACK < pendingDeckLuma) {
            if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 더 어두움($luma < $pendingDeckLuma)")
            return
        }
        val grid = analyzer.cropDeckGrid(frame)
        if (grid == null) {
            if (BuildConfig.DEBUG) DiagnosticLog.write(this, "덱 그림 거름: 카드 자리를 못 잡음")
            return
        }
        pendingDeckGrid?.recycle()
        pendingDeckGrid = grid
        pendingDeckSrcWidth = frame.width
        if (sharper || luma > pendingDeckLuma) pendingDeckLuma = luma
        if (BuildConfig.DEBUG) {
            DiagnosticLog.write(this, "덱 그림 간직: 밝기 $luma, ${grid.width}x${grid.height}")
        }
    }

    /** 판이 시작될 때 떠 둔 덱 그림을 기록에 붙인다. */
    private fun attachPendingDeckGrid() {
        val record = activeRecord ?: return
        val grid = pendingDeckGrid ?: return
        val name = runCatching { recordRepository.savePartyImage(record.id, grid) }.getOrNull()
        grid.recycle()
        pendingDeckGrid = null
        pendingDeckLuma = -1
        pendingDeckSrcWidth = 0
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
    private fun difficultyFromPreset(): Difficulty = when (activePreset.difficulty) {
        "normal" -> Difficulty.NORMAL
        "hard" -> Difficulty.HARD
        else -> Difficulty.UNKNOWN
    }

    /** 지나온 (층, 팩) 으로 난이도를 가린다. */
    private fun updateDifficulty() {
        if (runDifficulty != Difficulty.UNKNOWN) return
        // 루트에 적혀 있으면 추론할 것 없이 그대로 쓴다.
        difficultyFromPreset().let { if (it != Difficulty.UNKNOWN) { runDifficulty = it; return } }
        val floor = runState.currentFloor ?: return
        // 6 층 위는 하드에만 있다.
        if (floor >= 6) {
            runDifficulty = Difficulty.HARD
            return
        }
        val pack = repository.getPackById(runState.currentPackId) ?: return
        when (repository.difficultyHint(pack, floor)) {
            Difficulty.NORMAL -> normalVotes++
            Difficulty.HARD -> hardVotes++
            Difficulty.UNKNOWN -> return
        }
        // 한쪽이 둘 이상 앞서야 정한다. 팩 한 번 잘못 읽은 것으로는 안 뒤집힌다.
        if (hardVotes - normalVotes >= 2) runDifficulty = Difficulty.HARD
        else if (normalVotes - hardVotes >= 2) runDifficulty = Difficulty.NORMAL
    }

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

    private fun recordFloorProgress(newGiftIds: Collection<String>) {
        val record = activeRecord ?: return
        val floor = runState.currentFloor ?: return
        val elapsed = if (runStartedAtMs != 0L) {
            SystemClock.elapsedRealtime() - runStartedAtMs
        } else {
            record.elapsedMs
        }
        // 마지막 안전망. 그 층에 나올 수 없는 팩이면 기록에 적지 않는다.
        // 층을 모르는 프레임에서 읽힌 팩이 엉뚱한 층에 박히는 것을 막는다.
        val packIdForFloor = runState.currentPackId?.takeIf { id ->
            val pack = repository.getPackById(id)
            pack == null || repository.canAppearOn(pack, floor, runDifficulty)
        }
        // 테마팩 한정 기프트는 자기 팩 층에서만 나온다. 그러니 적힐 자리는
        // '지금 층'이 아니라 '그 기프트의 팩을 쓴 층'이다. 보유 목록 동기화가
        // 이전 층 것을 함께 돌려줘도 제 층으로 가고, 어느 층 팩에도 속하지
        // 않는 것은 오독이므로 아무 데도 적지 않는다.
        var updated = record
        val hereGiftIds = mutableListOf<String>()
        for (giftId in newGiftIds) {
            val owner = repository.getPackIdOfGift(giftId)
            if (owner == null || owner == packIdForFloor) {
                hereGiftIds += giftId
                continue
            }
            val homeFloor = updated.floors.firstOrNull { it.packId == owner }?.floor
            when {
                homeFloor != null ->
                    updated = recordRepository.mergeFloor(updated, homeFloor, owner, listOf(giftId))
                // 이 층의 팩을 아직 못 읽었으면 가릴 근거가 없다. 지금 층에 둔다.
                packIdForFloor == null -> hereGiftIds += giftId
                else -> Unit
            }
        }
        updated = recordRepository
            .mergeFloor(updated, floor, packIdForFloor, hereGiftIds, elapsed)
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

    /** 한 시간을 넘으면 H:MM:SS, 아니면 MM:SS. */
    private fun formatElapsed(elapsedMs: Long): String {
        val total = (elapsedMs / 1000L).coerceAtLeast(0L)
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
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
