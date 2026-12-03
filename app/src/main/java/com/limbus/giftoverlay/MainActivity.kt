package com.limbus.giftoverlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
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
import com.limbus.giftoverlay.service.OverlayCaptureService
import com.limbus.giftoverlay.util.LimbusButtonEffects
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
    private var stopwatchEnabled: Boolean = false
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
                putExtra(OverlayCaptureService.EXTRA_STOPWATCH_ENABLED, stopwatchEnabled)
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
        stopwatchEnabled = prefs.getBoolean("stopwatch_enabled", false)
        binding.seekOverlaySize.progress = currentSizeProgress
        binding.tvSizeLabel.text = "오버레이 크기 $currentSizeProgress"
        binding.switchStopwatch.isChecked = stopwatchEnabled
        updateStopwatchStateLabel(stopwatchEnabled)
        setupListeners()
        LimbusButtonEffects.applyToAllButtons(binding.root)
        updateRouteButtonLabel()
        OverlayCaptureService.showStandbyNotification(this)
        val isAutoStart = intent?.getBooleanExtra(OverlayCaptureService.EXTRA_AUTO_START, false) == true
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

    private fun updateStopwatchStateLabel(enabled: Boolean) {
        binding.tvStopwatchState.text = if (enabled) "켜짐" else "꺼짐"
        binding.tvStopwatchState.setTextColor(
            Color.parseColor(if (enabled) "#F4DAA2" else "#8C7E6D")
        )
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
        if (targetIntent?.getBooleanExtra(OverlayCaptureService.EXTRA_AUTO_START, false) == true) {
            targetIntent.removeExtra(OverlayCaptureService.EXTRA_AUTO_START)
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

        binding.rowStopwatchToggle.setOnClickListener {
            binding.switchStopwatch.isChecked = !binding.switchStopwatch.isChecked
        }

        binding.switchStopwatch.setOnCheckedChangeListener { _, isChecked ->
            stopwatchEnabled = isChecked
            updateStopwatchStateLabel(isChecked)
            getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("stopwatch_enabled", isChecked)
                .apply()
            if (OverlayCaptureService.isServiceRunning) {
                runCatching {
                    startService(
                        Intent(this@MainActivity, OverlayCaptureService::class.java)
                            .setAction(OverlayCaptureService.ACTION_SET_STOPWATCH_ENABLED)
                            .putExtra(OverlayCaptureService.EXTRA_STOPWATCH_ENABLED, isChecked)
                    )
                }
            }
        }

        binding.seekAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentAlpha = (30 + progress) / 100f
                binding.tvAlphaLabel.text = "투명도 ${(currentAlpha * 100).toInt()}%"
                if (fromUser && OverlayCaptureService.isServiceRunning) {
                    runCatching {
                        startService(
                            Intent(this@MainActivity, OverlayCaptureService::class.java)
                                .setAction(OverlayCaptureService.ACTION_SET_ALPHA)
                                .putExtra(OverlayCaptureService.EXTRA_ALPHA, currentAlpha)
                        )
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
                putExtra(OverlayCaptureService.EXTRA_STOPWATCH_ENABLED, stopwatchEnabled)
                        )
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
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
        val dlDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: cacheDir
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
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }
}
