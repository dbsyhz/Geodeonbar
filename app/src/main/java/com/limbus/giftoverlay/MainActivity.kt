package com.limbus.giftoverlay

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.databinding.ActivityMainBinding
import com.limbus.giftoverlay.service.OverlayCaptureService
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: PackRepository
    private var currentAlpha: Float = 0.65f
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
            }
            ContextCompat.startForegroundService(this, intent)
            binding.tvStatus.text = "상태: 자동 인식 실행 중 · 게임을 실행하세요."
        } else {
            Toast.makeText(this, "화면 캡처 권한이 취소되었습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        updateDeviceInfo()
        setupListeners()
        OverlayCaptureService.showStandbyNotification(this)
        handleAutoStartIntent(intent)
        checkGitHubAutoUpdate(manual = false)
        checkAppReleaseUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoStartIntent(intent)
    }

    private fun handleAutoStartIntent(targetIntent: Intent?) {
        if (targetIntent?.getBooleanExtra(OverlayCaptureService.EXTRA_AUTO_START, false) == true) {
            targetIntent.removeExtra(OverlayCaptureService.EXTRA_AUTO_START)
            if (Settings.canDrawOverlays(this)) {
                launchScreenCapturePrompt()
            } else {
                Toast.makeText(this, "먼저 1번 오버레이 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateDeviceInfo()
    }

    private fun updateDeviceInfo() {
        val m = ScreenLayoutCalculator.getSafeMetrics(this)
        val layout = ScreenLayoutCalculator.computeOverlayLayout(m)
        val iconCount = repository.countDownloadedIcons()
        binding.tvDeviceSummary.text =
            "기기: ${Build.MODEL} (${m.widthPx}x${m.heightPx}) · 안전여백 L:${m.safeLeft}/R:${m.safeRight} · 자동 아이콘 ${layout.iconSizePx}px\n저장된 아이콘: ${iconCount}개 · 데이터 경로: ${repository.dataDir.absolutePath}"
    }

    private fun setupListeners() {
        binding.btnOverlayPermission.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "이미 다른 앱 위에 표시 권한이 허용되어 있습니다.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnStartService.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "먼저 1번 오버레이 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                launchScreenCapturePrompt()
            }
        }

        binding.btnStopService.setOnClickListener {
            startService(Intent(this, OverlayCaptureService::class.java).setAction(OverlayCaptureService.ACTION_STOP))
            binding.tvStatus.text = "상태: 중지됨"
        }

        binding.seekAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentAlpha = (30 + progress) / 100f
                binding.tvAlphaLabel.text = "오버레이 투명도: ${(currentAlpha * 100).toInt()}%"
                if (fromUser) {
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

        binding.btnReloadData.setOnClickListener {
            binding.tvStatus.text = "상태: GitHub 최신 데이터 확인 중..."
            checkGitHubAutoUpdate(manual = true)
        }

        binding.btnResetRun.setOnClickListener {
            startService(Intent(this, OverlayCaptureService::class.java).setAction(OverlayCaptureService.ACTION_RESET_RUN))
            binding.tvStatus.text = "상태: 한 판 보유 기록 초기화 완료"
        }

        binding.btnPreviewOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "먼저 1번 오버레이 권한을 허용해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startService(Intent(this, OverlayCaptureService::class.java).setAction(OverlayCaptureService.ACTION_PREVIEW))
            binding.tvStatus.text = "상태: 미리보기 표시 중 (첫 번째 아이콘 빨간색 테스트)"
        }
    }

    private fun checkGitHubAutoUpdate(manual: Boolean) {
        uiScope.launch {
            val res = withContext(Dispatchers.IO) { repository.syncFromGitHub() }
            if (res.updated) {
                runCatching {
                    startService(
                        Intent(this@MainActivity, OverlayCaptureService::class.java)
                            .setAction(OverlayCaptureService.ACTION_RELOAD_DATA)
                    )
                }
                updateDeviceInfo()
                binding.tvStatus.text =
                    "상태: 최신 데이터 자동 업데이트 완료 (v${res.version} · ${res.packCount}개 팩 · 신규 아이콘 ${res.downloadedIcons}개)"
            } else if (manual) {
                val loaded = repository.reload()
                updateDeviceInfo()
                binding.tvStatus.text =
                    "상태: 이미 최신 버전입니다 (v${loaded.version} · ${loaded.packs.size}개 팩)"
            }
        }
    }

    private fun checkAppReleaseUpdate() {
        val currentVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")

        uiScope.launch {
            val release = withContext(Dispatchers.IO) {
                repository.checkLatestRelease(currentVersion)
            } ?: return@launch

            if (isFinishing || isDestroyed) return@launch
            val summary = if (release.body.length > 260) {
                release.body.take(260) + "..."
            } else {
                release.body.ifBlank { "새로운 버전(${release.tagName})이 GitHub에 올라왔습니다." }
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
            Toast.makeText(this, "앱 업데이트를 위해 '출처를 알 수 없는 앱 설치'를 허용해 주세요.", Toast.LENGTH_LONG).show()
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
        binding.tvStatus.text = "상태: 업데이트 APK 다운로드 시작 ($tagName)..."

        uiScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository.downloadApk(apkUrl, apkFile) { pct ->
                    runOnUiThread {
                        binding.tvStatus.text = "상태: 업데이트 APK 다운로드 중... $pct%"
                    }
                }
            }
            if (!ok) {
                binding.tvStatus.text = "상태: APK 다운로드 실패. 네트워크를 확인해 주세요."
                Toast.makeText(this@MainActivity, "APK 다운로드에 실패했습니다.", Toast.LENGTH_SHORT).show()
                return@launch
            }

            binding.tvStatus.text = "상태: 다운로드 완료 · 설치 화면을 여는 중..."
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
