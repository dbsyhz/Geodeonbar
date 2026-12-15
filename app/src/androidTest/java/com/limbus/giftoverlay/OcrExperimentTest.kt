package com.limbus.giftoverlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * OCR 전처리 실험. 성적표와 달리 앱 코드를 거치지 않고, 같은 영역을 여러 방식으로
 * 처리해 ML Kit 에 바로 넣고 읽은 글자를 나란히 찍는다. 한 번 실행으로 어느 처리가
 * 읽히는지 가린다. 결과는 logcat GDB_REPORT, 넣은 그림은 recognition-report/ocr/.
 *
 * 실행 인자: cases(파일 이름 앞부분, 쉼표로), roi(지금은 owned_plate 만).
 */
@RunWith(AndroidJUnit4::class)
class OcrExperimentTest {

    private val recognizer = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())

    @Test
    fun experiment() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val assets = inst.context.assets
        val args = InstrumentationRegistry.getArguments()
        val only = args.getString("cases").orEmpty().split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        val labels = JSONObject(assets.open("testdata/labels.json").bufferedReader().use { it.readText() })
            .getJSONArray("cases")
        val outDir = File(inst.targetContext.getExternalFilesDir(null), "recognition-report").apply {
            deleteRecursively(); mkdirs()
        }
        val out = StringBuilder("# OCR 전처리 실험 (보유 창 이름판)\n\n| 장면 | 정답 | 처리 | 읽은 글자 |\n|---|---|---|---|\n")
        val seen = mutableSetOf<String>()
        for (i in 0 until labels.length()) {
            val c = labels.getJSONObject(i)
            val file = c.getString("file")
            if (c.getString("kind") != "owned" || !seen.add(file)) continue
            if (only.isNotEmpty() && only.none { file.startsWith(it) }) continue
            val frame = assets.open("testdata/images/$file").use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } ?: continue
            val rect = ScreenLayoutCalculator.computeOcrRois(frame.width, frame.height).giftListBody
            val crop = Bitmap.createBitmap(frame, rect.left, rect.top, rect.width(), rect.height())
            val dir = File(outDir, "ocr/" + file.substringBeforeLast('.')).apply { mkdirs() }
            for ((name, bmp) in variants(crop)) {
                val text = runCatching {
                    Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 20, TimeUnit.SECONDS).text
                }.getOrElse { "(오류 ${it.javaClass.simpleName})" }
                File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                out.append("| ${file.take(3)} | ${c.optString("owned_include")} | $name | ${text.replace("\n", "/").ifEmpty { "(빈칸)" }} |\n")
                bmp.recycle()
            }
            crop.recycle()
            frame.recycle()
        }
        out.lines().forEach { Log.i(TAG, it) }
    }

    /** 이름판에서 채도 높은 픽셀(바탕)의 평균 색 */
    private fun plateMean(src: Bitmap): IntArray {
        val sum = LongArray(3)
        var n = 0
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        for (c in px) {
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mx > 120 && mx - mn > 120) { sum[0] += r.toLong(); sum[1] += g.toLong(); sum[2] += b.toLong(); n++ }
        }
        return if (n == 0) intArrayOf(128, 128, 128) else IntArray(3) { (sum[it] / n).toInt() }
    }

    private fun draw(src: Bitmap, w: Int, h: Int, srcRect: Rect? = null, dst: Rect? = null,
                     bg: Int? = null, filter: ColorMatrix? = null): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (bg != null) canvas.drawColor(bg)
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { if (filter != null) colorFilter = ColorMatrixColorFilter(filter) }
        canvas.drawBitmap(src, srcRect ?: Rect(0, 0, src.width, src.height), dst ?: Rect(0, 0, w, h), p)
        return out
    }

    private fun gray() = ColorMatrix().apply { setSaturation(0f) }

    /** 한 채널만 늘려 흑백으로. invert 면 글자가 검게 */
    private fun channel(ch: Int, gain: Float, offset: Float, invert: Boolean): ColorMatrix {
        val row = FloatArray(5).also { it[ch] = if (invert) -gain else gain; it[4] = if (invert) 255f - offset else offset }
        return ColorMatrix(row + row + row + floatArrayOf(0f, 0f, 0f, 1f, 0f))
    }

    private fun variants(src: Bitmap): List<Pair<String, Bitmap>> {
        val w = src.width; val h = src.height
        val mean = plateMean(src)
        val ch = (0..2).minByOrNull { mean[it] } ?: 2
        val inner = Rect((w * 0.06f).toInt(), (h * 0.16f).toInt(), (w * 0.94f).toInt(), (h * 0.84f).toInt())
        val pad = h / 2
        val padded = Rect(pad, pad, pad + w, pad + h)
        val plateColor = Color.rgb(mean[0], mean[1], mean[2])
        val invGray = ColorMatrix(floatArrayOf(
            -0.299f, -0.587f, -0.114f, 0f, 255f, -0.299f, -0.587f, -0.114f, 0f, 255f,
            -0.299f, -0.587f, -0.114f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        val chName = "RGB"[ch]
        return listOf(
            "01_color" to draw(src, w, h),
            "02_gray" to draw(src, w, h, filter = gray()),
            "03_gray_invert" to draw(src, w, h, filter = invGray),
            "04_ch${chName}" to draw(src, w, h, filter = channel(ch, 1.8f, -50f, false)),
            "05_ch${chName}_invert" to draw(src, w, h, filter = channel(ch, 1.8f, -50f, true)),
            "06_color_inner" to draw(src, inner.width(), inner.height(), srcRect = inner),
            "07_ch${chName}_inner" to draw(src, inner.width(), inner.height(), srcRect = inner, filter = channel(ch, 1.8f, -50f, false)),
            "08_color_pad" to draw(src, w + pad * 2, h + pad * 2, dst = padded, bg = plateColor),
            "09_ch${chName}_invert_pad" to draw(src, w + pad * 2, h + pad * 2, dst = padded, bg = Color.BLACK,
                filter = channel(ch, 1.8f, -50f, true)).also { b ->
                // 바탕을 흰색으로: 채널 반전 뒤 바탕이 밝아지므로 여백도 흰색으로 다시 칠한다
                Canvas(b).apply {
                    val wp = Paint().apply { color = Color.WHITE }
                    drawRect(0f, 0f, b.width.toFloat(), pad.toFloat(), wp)
                    drawRect(0f, (pad + h).toFloat(), b.width.toFloat(), b.height.toFloat(), wp)
                    drawRect(0f, 0f, pad.toFloat(), b.height.toFloat(), wp)
                    drawRect((pad + w).toFloat(), 0f, b.width.toFloat(), b.height.toFloat(), wp)
                }
            },
            "10_color_half" to draw(src, w / 2, h / 2),
            "11_color_x1_5" to draw(src, w * 3 / 2, h * 3 / 2),
            "12_ch${chName}_x1_5" to draw(src, w * 3 / 2, h * 3 / 2, filter = channel(ch, 1.8f, -50f, false))
        )
    }

    companion object {
        private const val TAG = "GDB_REPORT"
    }
}
