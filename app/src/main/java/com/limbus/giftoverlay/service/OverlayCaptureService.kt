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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.limbus.giftoverlay.BuildConfig
import com.limbus.giftoverlay.MainActivity
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.model.RunState
import com.limbus.giftoverlay.ocr.ScreenAnalyzer
import com.limbus.giftoverlay.overlay.GiftOverlayManager
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom

class OverlayCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.limbus.giftoverlay.ACTION_START"
        const val ACTION_STOP = "com.limbus.giftoverlay.ACTION_STOP"
        const val ACTION_RESET_RUN = "com.limbus.giftoverlay.ACTION_RESET_RUN"
        const val ACTION_RELOAD_DATA = "com.limbus.giftoverlay.ACTION_RELOAD_DATA"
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
        private const val CAPTURE_INTERVAL_MS = 400L
        private const val TAG = "GeodeonbarOcr"
        // 획득 애니메이션을 재생할 유효 시간. 이 시간이 지난 기프트는 조용히 표시만 한다.
        private const val ACQUIRE_ANIM_WINDOW_MS = 2_000L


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
    private var captureLoopJob: Job? = null

    private lateinit var repository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private var activePreset: RoutePreset = RoutePreset()
    private lateinit var overlayManager: GiftOverlayManager
    private lateinit var analyzer: ScreenAnalyzer

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val captureLock = Any()

    private var runState = RunState()
    private var nonMapFrameCount = 0
    private var wasOnNodeEnterScreen = false
    private var packSelectMissCount = 0
    private var lastFrameSignature = 0L
    private var unchangedFrameCount = 0
    private var lastDebugSummary = ""

    private var keepStandbyNotification = true

    private val projectionCallback = object : MediaProjection.Callback() {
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
                wasOnNodeEnterScreen = false
                packSelectMissCount = 0
                lastFrameSignature = 0L
                unchangedFrameCount = 0
                lastDebugSummary = ""
                overlayManager.hideAll()
                updateNotification("새 판 초기화 완료 · 1층 진입 대기 중")
            }

            ACTION_RELOAD_DATA -> {
                repository.reload()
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
        createOrResizeVirtualDisplay()

        captureLoopJob?.cancel()
        captureLoopJob = serviceScope.launch {
            while (isActive) {
                runCatching { processLatestFrame() }
                delay(CAPTURE_INTERVAL_MS)
            }
        }
    }

    private fun createOrResizeVirtualDisplay() {
        val projection = mediaProjection ?: return
        val metrics = ScreenLayoutCalculator.getSafeMetrics(this)
        // 고해상도(S26 Ultra QHD+)에서도 메모리·배터리 절약을 위해 가로 최대 1280px 기준으로 다운스케일 캡처
        val scale = if (metrics.widthPx > 1280) 1280f / metrics.widthPx else 1f
        val capW = (metrics.widthPx * scale).toInt().coerceAtLeast(320)
        val capH = (metrics.heightPx * scale).toInt().coerceAtLeast(180)
        val dpi = resources.displayMetrics.densityDpi

        synchronized(captureLock) {
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            imageReader = newReader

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

    private suspend fun processLatestFrame() {
        val image = synchronized(captureLock) {
            runCatching { imageReader?.acquireLatestImage() }.getOrNull()
        } ?: return
        val bitmap = try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val raw = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(buffer)
            if (rowPadding > 0) {
                Bitmap.createBitmap(raw, 0, 0, image.width, image.height).also { raw.recycle() }
            } else {
                raw
            }
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        } ?: return

        try {
            val metrics = ScreenLayoutCalculator.getSafeMetrics(this)
            val sameOrientation = (bitmap.width >= bitmap.height) == (metrics.widthPx >= metrics.heightPx)
            if (!sameOrientation) {
                // 세로(메인)에서 시작 후 가로(게임)로 전환됐는데 onConfigurationChanged가 누락된 경우 즉시 가상 디스플레이 리사이즈
                createOrResizeVirtualDisplay()
                withContext(Dispatchers.Main) {
                    overlayManager.refreshLayoutForOrientationChange()
                            }
                return
            }
            val scaleX = if (sameOrientation) {
                bitmap.width.toFloat() / metrics.widthPx.coerceAtLeast(1)
            } else {
                bitmap.width.toFloat() / metrics.heightPx.coerceAtLeast(1)
            }
            val scaledSafeLeft = if (sameOrientation) (metrics.safeLeft * scaleX).toInt() else 0
            val scaledSafeRight = if (sameOrientation) (metrics.safeRight * scaleX).toInt() else 0

            // 초고속 픽셀 시그니처 비교: 화면 변화가 없으면 OCR 생략 (배터리 절감 + 빠른 폴링)
            val sig = computeFrameSignature(bitmap)
            if (sig == lastFrameSignature && unchangedFrameCount < 5) {
                unchangedFrameCount++
                return
            }
            lastFrameSignature = sig
            unchangedFrameCount = 0

            val alreadyInDungeon = runState.currentFloor != null || runState.currentPackId != null || runState.acquiredGiftIds.isNotEmpty()
            val result = analyzer.analyzeFrame(bitmap, scaledSafeLeft, scaledSafeRight, skipObsCheck = alreadyInDungeon)
            // OCR 판정 근거를 디버그 빌드에서만 기록 (판정이 바뀐 순간에만 1줄, 릴리스에서는 완전 제거)
            if (BuildConfig.DEBUG && result.debugSummary.isNotBlank() && result.debugSummary != lastDebugSummary) {
                lastDebugSummary = result.debugSummary
                Log.d(TAG, result.debugSummary)
            }
            var stateChanged = false

            if (result.isRunClearVisible) {
                val hadRunData = runState.currentFloor != null ||
                    runState.currentPackId != null ||
                    runState.acquiredGiftIds.isNotEmpty()
                runState = RunState()
                nonMapFrameCount = 0
                wasOnNodeEnterScreen = false
                packSelectMissCount = 0
                withContext(Dispatchers.Main) {
                    overlayManager.hideAll()
                }
                if (hadRunData) {
                    updateNotification("전투 종료 감지 · 새 판 자동 초기화 완료")
                }
                return
            }

            if (result.newlyAcquiredGiftIds.isNotEmpty()) {
                val merged = runState.acquiredGiftIds + result.newlyAcquiredGiftIds
                if (merged != runState.acquiredGiftIds) {
                    val addedIds = result.newlyAcquiredGiftIds - runState.acquiredGiftIds
                    // 시작 관측·보유 목록 일괄 등록은 '지금 먹은 것'이 아니므로 시각을 남기지 않아 애니메이션에서 제외된다
                    val stamps = if (result.isBulkRegistration) {
                        runState.acquiredAtMs
                    } else {
                        val now = SystemClock.elapsedRealtime()
                        runState.acquiredAtMs + addedIds.associateWith { now }
                    }
                    runState = runState.copy(acquiredGiftIds = merged, acquiredAtMs = stamps)
                    stateChanged = true
                }
            }

            if (result.isPackSelectVisible) {
                nonMapFrameCount = 0
                packSelectMissCount = 0
                wasOnNodeEnterScreen = false
                val displayFloor = result.detectedFloor ?: runState.currentFloor?.let { (it + 1).coerceAtMost(15) }
                if (displayFloor == 1) {
                    runState = runState.copy(currentFloor = null, currentPackId = null)
                }
                val plannedPackIds: Set<String> = when (displayFloor) {
                    in 1..4 -> activePreset.floors.filter { it.floor == displayFloor }.map { it.packId }.toSet()
                    in 5..10 -> activePreset.floors.filter { it.floor in 5..10 }.map { it.packId }.toSet()
                    in 11..15 -> activePreset.floors.filter { it.floor in 11..15 }.map { it.packId }.toSet()
                    else -> emptySet()
                }
                val matchedCenters = result.visiblePackSlots
                    .filter { it.packId in plannedPackIds }
                    .map { it.centerXRatio }

                withContext(Dispatchers.Main) {
                    if (matchedCenters.isNotEmpty()) {
                        overlayManager.showPackHighlightFrames(matchedCenters)
                    } else {
                        overlayManager.hideAll()
                    }
                }
                return
            }

            if (result.isNodeEnterVisible) {
                nonMapFrameCount = 0
                wasOnNodeEnterScreen = true
                withContext(Dispatchers.Main) {
                    overlayManager.hideAll()
                }
                return
            }

            // 획득 팝업 프레임은 맵/상점 플래그가 모두 false 라 예전에는 렌더를 건너뛰었다.
            // 그 프레임이 유일하게 stateChanged=true 인 프레임이므로 반드시 포함해야 획득 표시와 애니메이션이 나온다.
            val keepOverlayVisible = result.isDungeonMapVisible ||
                result.isShopOrRestVisible ||
                result.newlyAcquiredGiftIds.isNotEmpty()
            if (keepOverlayVisible) {
                nonMapFrameCount = 0
                if (result.isShopOrRestVisible) {
                    wasOnNodeEnterScreen = false
                }
                val newPackId = result.detectedPackId
                if (result.isDungeonMapVisible &&
                    (newPackId != runState.currentPackId ||
                        (result.detectedFloor != null && result.detectedFloor != runState.currentFloor))
                ) {
                    val updatedFloor = result.detectedFloor ?: runState.currentFloor
                    runState = runState.copy(
                        currentFloor = updatedFloor,
                        currentPackId = newPackId
                    )
                    stateChanged = true
                }
            } else {
                nonMapFrameCount++
            }

            val pack = repository.getPackById(runState.currentPackId)
            if (pack != null && pack.gifts.isNotEmpty()) {
                for (g in pack.gifts) {
                    if (repository.loadGiftIcon(g) == null) {
                        repository.loadGiftIconRemoteOrCache(g)
                    }
                }
            }
            val targetGiftIds = routeRepository.getTargetGiftIdsForPack(activePreset, pack?.packId, runState.currentFloor)

            val hasEnteredFloor = runState.currentFloor != null || runState.currentPackId != null
            if (keepOverlayVisible && hasEnteredFloor) {
                if (stateChanged || !overlayManager.isVisible()) {
                    val animDeadline = SystemClock.elapsedRealtime() - ACQUIRE_ANIM_WINDOW_MS
                    val justAcquired = runState.acquiredAtMs
                        .filterValues { it >= animDeadline }
                        .keys
                    withContext(Dispatchers.Main) {
                        overlayManager.showOrUpdate(
                            pack,
                            runState.acquiredGiftIds,
                            targetGiftIds = targetGiftIds,
                            showEmptyMessage = false,
                            justAcquiredGiftIds = justAcquired
                        )
                    }
                }
            } else if (overlayManager.isPackSelectRouteVisible()) {
                // 팩 선택 루트 안내가 떠 있을 때는 1~2프레임 OCR 흔들림으로 깜빡이지 않도록 3프레임 연속 미감지 시 숨김
                packSelectMissCount++
                if (packSelectMissCount >= 3) {
                    packSelectMissCount = 0
                    withContext(Dispatchers.Main) {
                        overlayManager.hideAll()
                    }
                }
            } else if (!hasEnteredFloor || wasOnNodeEnterScreen || nonMapFrameCount >= 2) {
                wasOnNodeEnterScreen = false
                withContext(Dispatchers.Main) {
                    overlayManager.hideAll()
                }
            }

            if (stateChanged) {
                updateNotification(
                    "${runState.currentFloor ?: "?"}층 · ${pack?.packName ?: "고유에깊 없음"} (보유 ${runState.acquiredGiftIds.size}개)"
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun computeFrameSignature(bmp: Bitmap): Long {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return 0L
        var hash = 1125899906842597L
        for (ry in 1..4) {
            val y = (h * ry) / 5
            for (rx in 1..6) {
                val x = (w * rx) / 7
                // 미세한 1~2bit 노이즈를 무시하도록 상위 5비트만 양자화
                val px = bmp.getPixel(x, y) and 0x00F8F8F8
                hash = hash * 31L + px.toLong()
            }
        }
        return hash
    }

    private fun stopProjectionResources() {
        captureLoopJob?.cancel()
        captureLoopJob = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("거던바 실행 중")
            .setContentText(statusText)
            .setOngoing(true)
            .addAction(0, "새 판 초기화", resetIntent)
            .addAction(0, "종료", stopIntent)
            .build()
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
