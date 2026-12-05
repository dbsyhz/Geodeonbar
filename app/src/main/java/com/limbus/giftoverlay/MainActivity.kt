package com.limbus.giftoverlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.animation.DecelerateInterpolator
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.databinding.ActivityMainBinding
import com.limbus.giftoverlay.overlay.GiftOverlayManager.Companion.DEFAULT_PER_COLUMN
import com.limbus.giftoverlay.overlay.GiftOverlayManager.Companion.MAX_PER_COLUMN
import com.limbus.giftoverlay.service.OverlayCaptureService
import com.limbus.giftoverlay.util.LimbusButtonEffects
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private var introPlayed = false
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private var currentAlpha: Float = 1.0f
    private var currentSizeProgress: Int = 30
    private var currentPerColumn: Int = DEFAULT_PER_COLUMN
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        launchScreenCapturePrompt()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, OverlayCaptureService::class.java).apply {
                action = OverlayCaptureService.ACTION_START
                putExtra(OverlayCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayCaptureService.EXTRA_RESULT_DATA, result.data)
                putExtra(OverlayCaptureService.EXTRA_ALPHA, currentAlpha)
                putExtra(OverlayCaptureService.EXTRA_SIZE_PROGRESS, currentSizeProgress)
                putExtra(OverlayCaptureService.EXTRA_PER_COLUMN, currentPerColumn)
            }
            ContextCompat.startForegroundService(this, intent)
            binding.tvStatus.text = "실행 중"
        } else {
            binding.tvStatus.text = "대기 중"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        routeRepository = RoutePresetRepository(this)
        val prefs = getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
        currentSizeProgress = prefs.getInt("overlay_size_progress", 30).coerceIn(0, 100)
        binding.seekOverlaySize.progress = currentSizeProgress
        binding.tvSizeLabel.text = "오버레이 크기 $currentSizeProgress"
        currentPerColumn = prefs.getInt("overlay_per_column", DEFAULT_PER_COLUMN).coerceIn(1, MAX_PER_COLUMN)
        // 불투명도만 저장되지 않아 앱을 껐다 켜면 항상 100% 로 돌아가고 있었다.
        currentAlpha = prefs.getFloat("overlay_alpha", 1.0f).coerceIn(0.30f, 1.0f)
        binding.seekAlpha.progress = ((currentAlpha * 100f).roundToInt() - 30).coerceIn(0, 70)
        binding.tvAlphaLabel.text = "불투명도 ${(currentAlpha * 100f).roundToInt()}%"
        binding.seekPerColumn.progress = currentPerColumn - 1
        binding.tvPerColumnLabel.text = "세로 한 줄에 ${currentPerColumn}개"
        updateSliderResetIcons()
        setupListeners()
        LimbusButtonEffects.applyToAllButtons(binding.root)
        val resetRadiusPx = 14f * resources.displayMetrics.density
        LimbusButtonEffects.attachFlameEffectToView(binding.btnResetAlpha, resetRadiusPx)
        LimbusButtonEffects.attachFlameEffectToView(binding.btnResetSize, resetRadiusPx)
        LimbusButtonEffects.attachFlameEffectToView(binding.btnResetPerColumn, resetRadiusPx)
        updateRouteButtonLabel()
        OverlayCaptureService.showStandbyNotification(this)
        val isAutoStart = intent?.getBooleanExtra(OverlayCaptureService.EXTRA_AUTO_START, false) == true &&
            OverlayCaptureService.verifyAutoStartToken(this, intent?.getStringExtra(OverlayCaptureService.EXTRA_AUTO_START_TOKEN))
        if (!introPlayed && !isAutoStart) {
            introPlayed = true
            binding.trainIntroView.playIntro { }
        }
        handleAutoStartIntent(intent)
        checkGitHubAutoUpdate()
        checkAppReleaseUpdate()
    }

    override fun onResume() {
        super.onResume()
        updateRouteButtonLabel()
    }

    private fun updateRouteButtonLabel() {
        val preset = routeRepository.getSelectedPreset()
        val label = preset.name.ifBlank { "슬롯 ${preset.slotIndex + 1}" }
        binding.btnRouteList.text = "루트 · $label"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoStartIntent(intent)
    }

    private fun handleAutoStartIntent(targetIntent: Intent?) {
        val wantsAutoStart = targetIntent?.getBooleanExtra(OverlayCaptureService.EXTRA_AUTO_START, false) == true
        val token = targetIntent?.getStringExtra(OverlayCaptureService.EXTRA_AUTO_START_TOKEN)
        targetIntent?.removeExtra(OverlayCaptureService.EXTRA_AUTO_START)
        targetIntent?.removeExtra(OverlayCaptureService.EXTRA_AUTO_START_TOKEN)
        if (wantsAutoStart && OverlayCaptureService.verifyAutoStartToken(this, token)) {
            startOverlayFlow()
        }
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "다른 앱 위에 표시 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchScreenCapturePrompt()
        }
    }

    private fun setupListeners() {
        binding.btnStartService.setOnClickListener {
            startOverlayFlow()
        }

        binding.btnStopService.setOnClickListener {
            startService(Intent(this, OverlayCaptureService::class.java).setAction(OverlayCaptureService.ACTION_STOP))
            binding.tvStatus.text = "중지됨"
        }

        binding.btnResetRun.setOnClickListener {
            startService(Intent(this, OverlayCaptureService::class.java).setAction(OverlayCaptureService.ACTION_RESET_RUN))
            binding.tvStatus.text = "초기화 완료"
        }

        binding.btnRouteList.setOnClickListener {
            startActivity(Intent(this, RouteListActivity::class.java))
        }


        binding.seekAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentAlpha = (30 + progress) / 100f
                binding.tvAlphaLabel.text = "불투명도 ${(currentAlpha * 100).roundToInt()}%"
                updateSliderResetIcons()
                if (fromUser) {
                    getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putFloat("overlay_alpha", currentAlpha)
                        .apply()
                    if (OverlayCaptureService.isServiceRunning) {
                        runCatching {
                            startService(
                                Intent(this@MainActivity, OverlayCaptureService::class.java)
                                    .setAction(OverlayCaptureService.ACTION_SET_ALPHA)
                                    .putExtra(OverlayCaptureService.EXTRA_ALPHA, currentAlpha)
                            )
                        }
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.seekOverlaySize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentSizeProgress = progress.coerceIn(0, 100)
                binding.tvSizeLabel.text = "오버레이 크기 $currentSizeProgress"
                updateSliderResetIcons()
                if (fromUser) {
                    getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putInt("overlay_size_progress", currentSizeProgress)
                        .apply()
                    runCatching {
                        startService(
                            Intent(this@MainActivity, OverlayCaptureService::class.java)
                                .setAction(OverlayCaptureService.ACTION_SET_SIZE)
                                .putExtra(OverlayCaptureService.EXTRA_SIZE_PROGRESS, currentSizeProgress)
                        )
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.seekPerColumn.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                applyPerColumn(progress + 1, persist = fromUser)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnResetPerColumn.setOnClickListener { v ->
            v.rotation = 0f
            v.animate().rotation(-360f).setDuration(320L).setInterpolator(DecelerateInterpolator()).start()
            binding.seekPerColumn.progress = DEFAULT_PER_COLUMN - 1
            applyPerColumn(DEFAULT_PER_COLUMN, persist = true)
        }

        binding.btnResetAlpha.setOnClickListener { v ->
            v.rotation = 0f
            v.animate().rotation(-360f).setDuration(320L).setInterpolator(DecelerateInterpolator()).start()
            currentAlpha = 1.0f
            binding.seekAlpha.progress = 70
            binding.tvAlphaLabel.text = "불투명도 100%"
            getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                .edit()
                .putFloat("overlay_alpha", 1.0f)
                .apply()
            updateSliderResetIcons()
            if (OverlayCaptureService.isServiceRunning) {
                runCatching {
                    startService(
                        Intent(this@MainActivity, OverlayCaptureService::class.java)
                            .setAction(OverlayCaptureService.ACTION_SET_ALPHA)
                            .putExtra(OverlayCaptureService.EXTRA_ALPHA, currentAlpha)
                    )
                }
            }
        }

        binding.btnResetSize.setOnClickListener { v ->
            v.rotation = 0f
            v.animate().rotation(-360f).setDuration(320L).setInterpolator(DecelerateInterpolator()).start()
            currentSizeProgress = 30
            binding.seekOverlaySize.progress = 30
            binding.tvSizeLabel.text = "오버레이 크기 30"
            updateSliderResetIcons()
            getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("overlay_size_progress", 30)
                .apply()
            if (OverlayCaptureService.isServiceRunning) {
                runCatching {
                    startService(
                        Intent(this@MainActivity, OverlayCaptureService::class.java)
                            .setAction(OverlayCaptureService.ACTION_SET_SIZE)
                            .putExtra(OverlayCaptureService.EXTRA_SIZE_PROGRESS, 30)
                    )
                }
            }
        }
    }

    private fun updateSliderResetIcons() {
        binding.btnResetAlpha.alpha = if (binding.seekAlpha.progress == 70) 0.30f else 1.0f
        binding.btnResetSize.alpha = if (currentSizeProgress == 30) 0.30f else 1.0f
        binding.btnResetPerColumn.alpha = if (currentPerColumn == DEFAULT_PER_COLUMN) 0.30f else 1.0f
    }

    private fun applyPerColumn(value: Int, persist: Boolean) {
        currentPerColumn = value.coerceIn(1, MAX_PER_COLUMN)
        binding.tvPerColumnLabel.text = "세로 한 줄에 ${currentPerColumn}개"
        updateSliderResetIcons()
        if (persist) {
            getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("overlay_per_column", currentPerColumn)
                .apply()
        }
        if (OverlayCaptureService.isServiceRunning) {
            runCatching {
                startService(
                    Intent(this, OverlayCaptureService::class.java)
                        .setAction(OverlayCaptureService.ACTION_SET_PER_COLUMN)
                        .putExtra(OverlayCaptureService.EXTRA_PER_COLUMN, currentPerColumn)
                )
            }
        }
    }

    private fun checkGitHubAutoUpdate() {
        uiScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { repository.syncFromGitHub() }.getOrNull() } ?: return@launch
            if (res.updated) {
                runCatching {
                    startService(
                        Intent(this@MainActivity, OverlayCaptureService::class.java)
                            .setAction(OverlayCaptureService.ACTION_RELOAD_DATA)
                    )
                }
                binding.tvStatus.text = "데이터 업데이트 완료 (v${res.version})"
            }
        }
    }

    private fun checkAppReleaseUpdate() {
        val currentVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.4"
        }.getOrDefault("1.0.4")

        uiScope.launch {
            val release = withContext(Dispatchers.IO) {
                runCatching { repository.checkLatestRelease(currentVersion) }.getOrNull()
            } ?: return@launch

            if (isFinishing || isDestroyed) return@launch
            val summary = if (release.body.length > 260) {
                release.body.take(260) + "..."
            } else {
                release.body.ifBlank { "새로운 버전(${release.tagName})이 올라왔습니다." }
            }
            val positiveLabel = if (!release.apkDownloadUrl.isNullOrBlank()) "바로 업데이트" else "다운로드 열기"
            AlertDialog.Builder(this@MainActivity)
                .setTitle("새 업데이트 있음 (${release.tagName})")
                .setMessage("현재 버전: v$currentVersion\n최신 버전: ${release.tagName}\n\n$summary")
                .setPositiveButton(positiveLabel) { _, _ ->
                    val apkUrl = release.apkDownloadUrl
                    if (!apkUrl.isNullOrBlank()) {
                        downloadAndInstallApk(apkUrl, release.tagName)
                    } else {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                        }
                    }
                }
                .setNegativeButton("나중에", null)
                .show()
        }
    }

    private fun downloadAndInstallApk(apkUrl: String, tagName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "'출처를 알 수 없는 앱 설치'를 허용해 주세요.", Toast.LENGTH_LONG).show()
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            startActivity(permIntent)
            return
        }

        val safeTag = tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dlDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(cacheDir, "apk").apply { mkdirs() }
        val apkFile = File(dlDir, "Geodeonbar-$safeTag.apk")
        binding.tvStatus.text = "다운로드 중... 0%"

        uiScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository.downloadApk(apkUrl, apkFile) { pct ->
                    runOnUiThread {
                        binding.tvStatus.text = "다운로드 중... $pct%"
                    }
                }
            }
            if (!ok) {
                binding.tvStatus.text = "다운로드 실패"
                Toast.makeText(this@MainActivity, "APK 다운로드에 실패했습니다.", Toast.LENGTH_SHORT).show()
                return@launch
            }

            binding.tvStatus.text = "설치 준비 완료"
            val contentUri = FileProvider.getUriForFile(
                this@MainActivity,
                "$packageName.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(installIntent) }
                .onFailure {
                    Toast.makeText(this@MainActivity, "설치 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun launchScreenCapturePrompt() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // createConfigForDefaultDisplay() 는 '전체 화면'으로 고정해 사용자의 선택지를 없앤다.
        // createConfigForUserChoice() 를 쓰면 시스템 선택기에 '전체 화면'과 '단일 앱'이
        // 모두 떠서 사용자가 매번 고를 수 있다. Android 13 이하에는 단일 앱 캡처가 없어
        // 전체 화면만 가능하다.
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }
}
