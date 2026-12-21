package com.limbus.giftoverlay.util

import android.content.Context
import android.os.Environment
import com.limbus.giftoverlay.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 판정 근거를 파일로 쌓는다. **디버그 빌드에서만 동작한다.**
 *
 * 릴리스에서는 [enabled] 가 false 라 어떤 함수도 파일을 건드리지 않는다.
 * logcat 을 쓰려면 개발자 옵션을 켜고 무선 디버깅을 붙이고 외부 앱까지
 * 깔아야 하는데, 알고 싶은 것은 "이 프레임을 무슨 화면으로 봤는가" 한
 * 줄뿐이다. 그 한 줄을 앱이 직접 적게 두면 설정이 필요 없다.
 *
 * 파일은 공유 인텐트가 바로 집어갈 수 있도록 FileProvider 가 이미 열어 둔
 * Download 폴더에 둔다.
 */
object DiagnosticLog {

    /** 디버그 빌드에서만 켜진다. */
    val enabled: Boolean get() = BuildConfig.DEBUG

    private const val FILE_NAME = "geodeonbar-diag.txt"

    /** 파일이 이보다 커지면 앞쪽 절반을 버린다. 한 판이면 충분히 들어간다. */
    private const val MAX_BYTES = 8L * 1024L * 1024L

    /** 획득·보유 판정이 난 프레임을 남기는 폴더와 최대 장수(넘으면 오래된 것부터 지운다) */
    private const val FRAMES_DIR = "diag_frames"
    private const val MAX_FRAMES = 150   // 원본 크기(장당 250~400KB)라 줄였다
    private val frameStamp = SimpleDateFormat("HHmmss_SSS", Locale.US)

    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    fun file(context: Context): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.cacheDir
        if (!dir.exists()) dir.mkdirs()
        return File(dir, FILE_NAME)
    }

    /** 한 줄 적는다. 실패해도 조용히 넘어간다. 진단이 앱을 멈추면 안 된다. */
    fun write(context: Context, line: String) {
        if (!enabled) return
        runCatching {
            synchronized(lock) {
                val f = file(context)
                if (f.length() > MAX_BYTES) trimHalf(f)
                f.appendText("${stamp.format(Date())}  $line\n")
            }
        }
    }

    fun clear(context: Context) {
        if (!enabled) return
        runCatching { file(context).writeText("") }
        runCatching { framesDir(context).listFiles()?.forEach { it.delete() } }
    }

    fun framesDir(context: Context): File =
        File(file(context).parentFile, FRAMES_DIR).also { if (!it.exists()) it.mkdirs() }

    /**
     * 판정이 난 프레임을 JPEG 로 남긴다. 이름은 시각_화면 이라 진단 줄과 맞춰 볼 수 있다.
     * [bmp] 는 이미 줄여 복사한 것을 넘긴다(여기서 recycle 한다). 뒤 스레드에서 부른다.
     */
    fun saveFrame(context: Context, bmp: android.graphics.Bitmap, label: String): String? {
        if (!enabled) { bmp.recycle(); return null }
        return runCatching {
            val dir = framesDir(context)
            val name = "${frameStamp.format(Date())}_$label.jpg"
            File(dir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
            dir.listFiles()?.sortedBy { it.lastModified() }?.let { all ->
                if (all.size > MAX_FRAMES) all.take(all.size - MAX_FRAMES).forEach { it.delete() }
            }
            name
        }.getOrNull().also { bmp.recycle() }
    }

    /** 진단 줄과 남긴 프레임을 zip 하나로 쓴다. */
    fun writeZip(context: Context, out: java.io.OutputStream) {
        java.util.zip.ZipOutputStream(out).use { zip ->
            val log = file(context)
            if (log.exists()) {
                zip.putNextEntry(java.util.zip.ZipEntry(log.name))
                log.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            framesDir(context).listFiles()?.sortedBy { it.name }?.forEach { f ->
                zip.putNextEntry(java.util.zip.ZipEntry("$FRAMES_DIR/${f.name}"))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** 앞쪽 절반을 버려 최근 기록만 남긴다. */
    private fun trimHalf(f: File) {
        val text = f.readText()
        val cut = text.indexOf('\n', text.length / 2)
        f.writeText(if (cut >= 0) text.substring(cut + 1) else "")
    }
}
