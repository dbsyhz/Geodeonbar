package com.limbus.giftoverlay

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorInflater
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.AnimationDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.data.RoutePresetRepository
import com.limbus.giftoverlay.data.RunRecordRepository
import com.limbus.giftoverlay.records.RecordDetailActivity
import com.limbus.giftoverlay.records.RunRecordAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import com.limbus.giftoverlay.databinding.ActivityMainBinding
import com.limbus.giftoverlay.service.OverlayCaptureService
import com.limbus.giftoverlay.util.DiagnosticLog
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
        private val TAB_ACTIVE_COLOR = 0xFFFFEBD6.toInt()
        private val TAB_IDLE_COLOR = 0xFF9C8A6E.toInt()
        private var introPlayed = false
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: PackRepository
    private lateinit var routeRepository: RoutePresetRepository
    private lateinit var recordRepository: RunRecordRepository
    private var recordAdapter: RunRecordAdapter? = null
    private var chugAnimator: Animator? = null
    private var currentAlpha: Float = 1.0f
    private var currentSizeProgress: Int = 30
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
                pendingResumeRecordId?.let { putExtra(OverlayCaptureService.EXTRA_RESUME_RECORD_ID, it) }
            }
            pendingResumeRecordId = null
            ContextCompat.startForegroundService(this, intent)
            setStatus("실행 중", running = true)
        } else {
            setStatus("대기 중", running = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = PackRepository(this).also { it.ensureDefaultFilesAndLoad() }
        routeRepository = RoutePresetRepository(this)
        recordRepository = RunRecordRepository(this)
        setUpTabs()
        val prefs = getSharedPreferences("geodeonbar_prefs", Context.MODE_PRIVATE)
        currentSizeProgress = prefs.getInt("overlay_size_progress", 30).coerceIn(0, 100)
        binding.seekOverlaySize.progress = currentSizeProgress
        binding.tvSizeLabel.text = "오버레이 크기 $currentSizeProgress"
        // 불투명도만 저장되지 않아 앱을 껐다 켜면 항상 100% 로 돌아가고 있었다.
        currentAlpha = prefs.getFloat("overlay_alpha", 1.0f).coerceIn(0.30f, 1.0f)
        binding.seekAlpha.progress = ((currentAlpha * 100f).roundToInt() - 30).coerceIn(0, 70)
        binding.tvAlphaLabel.text = "불투명도 ${(currentAlpha * 100f).roundToInt()}%"
        updateSliderResetIcons()
        setupListeners()
        LimbusButtonEffects.applyToAllButtons(binding.root)
        val resetRadiusPx = 14f * resources.displayMetrics.density
        LimbusButtonEffects.attachFlameEffectToView(binding.btnResetAlpha, resetRadiusPx)
        LimbusButtonEffects.attachFlameEffectToView(binding.btnResetSize, resetRadiusPx)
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
        addDiagnosticButton()
    }

    /**
     * 진단 기록 공유 버튼. 디버그 빌드에서만 붙인다.
     *
     * 레이아웃 XML 은 건드리지 않고 여기서 붙인다. 릴리스 화면에는 이 버튼이
     * 존재하지도 않는다.
     */
    /** 진단 기록을 휴대폰의 원하는 폴더(다운로드 등)에 파일로 저장한다. */
    private val saveDiagnosticLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ok = runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                DiagnosticLog.file(this).inputStream().use { it.copyTo(out) }
            } ?: error("no stream")
        }.isSuccess
        Toast.makeText(this, if (ok) "저장됨" else "저장 실패", Toast.LENGTH_SHORT).show()
    }

    /** 진단 기록 보내기 / 저장 버튼. 길게 누르면 기록을 비운다. */
    private fun addDiagnosticButton() {
        if (!DiagnosticLog.enabled) return
        val panel = binding.tvStatus.parent as? LinearLayout ?: return
        val density = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = (density * 10f).toInt() }
        }
        fun diagButton(label: String, onClick: () -> Unit) = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_normal)
            setTextColor(0xFFF4DAA2.toInt())
            textSize = 15f
            typeface = ResourcesCompat.getFont(this@MainActivity, R.font.limbus_title)
            setPadding(
                (density * 14f).toInt(), (density * 10f).toInt(),
                (density * 14f).toInt(), (density * 10f).toInt()
            )
            setOnClickListener { onClick() }
            setOnLongClickListener {
                DiagnosticLog.clear(this@MainActivity)
                Toast.makeText(this@MainActivity, "진단 기록을 비웠습니다", Toast.LENGTH_SHORT).show()
                true
            }
        }
        val send = diagButton("진단 보내기") { shareDiagnosticLog() }
        val save = diagButton("진단 저장") { saveDiagnosticLog() }
        row.addView(send, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .also { it.marginEnd = (density * 10f).toInt() })
        row.addView(save, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(row)
        LimbusButtonEffects.attachFlameEffectToView(send, 4f * density)
        LimbusButtonEffects.attachFlameEffectToView(save, 4f * density)
    }

    private fun saveDiagnosticLog() {
        val file = DiagnosticLog.file(this)
        if (!file.exists() || file.length() == 0L) {
            Toast.makeText(this, "아직 기록이 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.KOREA).format(java.util.Date())
        runCatching { saveDiagnosticLauncher.launch("geodeonbar_diag_$stamp.txt") }
            .onFailure { Toast.makeText(this, "저장 실패", Toast.LENGTH_SHORT).show() }
    }

    private fun shareDiagnosticLog() {
        val file = DiagnosticLog.file(this)
        if (!file.exists() || file.length() == 0L) {
            Toast.makeText(this, "아직 기록이 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, "진단 기록 보내기")) }
            .onFailure { Toast.makeText(this, "공유할 앱이 없습니다", Toast.LENGTH_SHORT).show() }
    }

    override fun onResume() {
        super.onResume()
        updateRouteButtonLabel()
        // 기록 탭을 보고 있는 동안 판이 진행될 수 있으므로 돌아올 때마다 다시 읽는다
        if (binding.pageRecords.visibility == View.VISIBLE) {
            reloadRecords()
        }
    }

    private fun setUpTabs() {
        val adapter = RunRecordAdapter(
            packRepository = repository,
            scope = uiScope,
            onClick = { record ->
                startActivity(
                    Intent(this, RecordDetailActivity::class.java)
                        .putExtra(RecordDetailActivity.EXTRA_RECORD_ID, record.id)
                )
            },
            onLongClick = { record -> confirmDeleteRecord(record.id, record.title) }
        )
        recordAdapter = adapter
        binding.rvRecords.layoutManager = LinearLayoutManager(this)
        binding.rvRecords.adapter = adapter

        binding.tabMain.setOnClickListener { selectTab(showRecords = false) }
        binding.tabRecords.setOnClickListener { selectTab(showRecords = true) }
        // 누름 모양은 셀렉터가 그리므로 진동만 따로 붙인다
        LimbusButtonEffects.attachHapticOnly(binding.tabMain)
        LimbusButtonEffects.attachHapticOnly(binding.tabRecords)
        selectTab(showRecords = false)
    }

    /**
     * 메인화면 탭이 켜지면 기관차가 달린다.
     * 연기는 12장짜리 프레임 애니메이션이고, 덜컹거림은 회전과 좌우 흔들림을
     * 함께 거는 애니메이터다. 꺼지면 멈춰 세우고 정지 그림으로 되돌린다.
     */
    private fun startMainTabTrain() {
        val icon = binding.tabMainIcon
        icon.alpha = 1f
        if ((icon.drawable as? AnimationDrawable)?.isRunning != true) {
            icon.setImageResource(R.drawable.anim_train_running)
            (icon.drawable as? AnimationDrawable)?.start()
        }
        if (chugAnimator?.isRunning != true) {
            chugAnimator = AnimatorInflater.loadAnimator(this, R.animator.anim_train_chug_shake).apply {
                setTarget(icon)
                start()
            }
        }
    }

    private fun stopMainTabTrain() {
        chugAnimator?.cancel()
        chugAnimator = null
        (binding.tabMainIcon.drawable as? AnimationDrawable)?.stop()
        binding.tabMainIcon.apply {
            setImageResource(R.drawable.ic_train_idle)
            alpha = 0.5f
            rotation = 0f
            translationX = 0f
        }
    }

    /** 영사기는 색을 입히지 않고 꺼진 쪽만 흐리게 둔다. 금색 결을 살리려고. */
    private fun startRecordsProjector() {
        binding.tabRecordsIcon.alpha = 1f
        (binding.tabRecordsIcon.drawable as? AnimatedVectorDrawable)?.let {
            if (!it.isRunning) it.start()
        }
    }

    private fun stopRecordsProjector() {
        binding.tabRecordsIcon.alpha = 0.5f
        (binding.tabRecordsIcon.drawable as? AnimatedVectorDrawable)?.reset()
    }

    /** 상태 표시줄. 앞의 점은 돌고 있으면 초록, 아니면 붉게 둔다. */
    private fun setStatus(text: String, running: Boolean) {
        binding.tvStatus.text = text
        binding.tvStatus.compoundDrawableTintList = ColorStateList.valueOf(
            if (running) 0xFF6FBF73.toInt() else 0xFFCE2D3D.toInt()
        )
    }

    /** 선택된 탭은 앰버 프레임, 나머지는 어두운 프레임. 앱의 다른 버튼과 같은 리소스다. */
    private fun selectTab(showRecords: Boolean) {
        // GONE 으로 두면 틀의 높이가 사라져 독이 위로 올라온다.
        // INVISIBLE 이면 자리는 그대로라 기록 화면이 메인과 같은 크기를 쓴다.
        binding.pageMain.visibility = if (showRecords) View.INVISIBLE else View.VISIBLE
        binding.pageRecords.visibility = if (showRecords) View.VISIBLE else View.GONE
        // 독 탭은 눌림/선택/기본을 셀렉터가 알아서 고른다.
        binding.tabMain.isSelected = !showRecords
        binding.tabRecords.isSelected = showRecords
        val mainColor = if (showRecords) TAB_IDLE_COLOR else TAB_ACTIVE_COLOR
        val recordsColor = if (showRecords) TAB_ACTIVE_COLOR else TAB_IDLE_COLOR
        binding.tabMainText.setTextColor(mainColor)
        binding.tabRecordsText.setTextColor(recordsColor)
        // 두 아이콘 모두 색을 입히지 않는다. 연기와 차체, 렌즈와 빔처럼
        // 한 그림 안에서 색이 갈려 있어 한 색으로 칠하면 뭉개진다.
        if (showRecords) {
            stopMainTabTrain()
            startRecordsProjector()
        } else {
            stopRecordsProjector()
            startMainTabTrain()
        }
        if (showRecords) reloadRecords()
    }

    private fun reloadRecords() {
        val records = runCatching { recordRepository.all() }.getOrDefault(emptyList())
        recordAdapter?.submit(records)
        binding.tvRecordsEmpty.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun confirmDeleteRecord(id: String, title: String) {
        AlertDialog.Builder(this)
            .setTitle("기록 삭제")
            .setMessage(title)
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ ->
                runCatching { recordRepository.delete(id) }
                reloadRecords()
            }
            .show()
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

    /** 시작 창에서 이어하기로 고른 기록. 캡처 허용을 받은 뒤 서비스에 넘긴다. */
    private var pendingResumeRecordId: String? = null

    /** 새로하기 / 이어하기를 먼저 고른다. 캡처 허용 창보다 앞에 둔다. */
    private fun startOverlayFlow() {
        val records = runCatching { com.limbus.giftoverlay.data.RunRecordRepository(this).all() }.getOrDefault(emptyList())
        ResumeRunPicker.show(this, records) { recordId ->
            pendingResumeRecordId = recordId
            startOverlayPermissions()
        }
    }

    private fun startOverlayPermissions() {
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
            setStatus("중지됨", running = false)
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
