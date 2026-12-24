package com.limbus.giftoverlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.records.ChamferFillDrawable
import com.limbus.giftoverlay.records.IdentityFrameDrawable
import com.limbus.giftoverlay.records.KeywordMark
import com.limbus.giftoverlay.records.TierMark
import com.limbus.giftoverlay.util.LimbusButtonEffects
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 키워드 마크가 기프트 칸마다 실제로 그려지는지 본다. 루트 만들기 칸(불꽃+금테 위)과
 * 기록 칸(금테만)을 같은 방식으로 만들어 그림으로 떠서, 오른쪽 아래에 마크 색이 있는지
 * 센다. 결과는 logcat GDB_REPORT, 그림은 recognition-report/ocr/.
 */
@RunWith(AndroidJUnit4::class)
class KeywordMarkCheckTest {

    private fun report(line: String) = Log.i("GDB_REPORT", line)

    @Test
    fun check() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val repo = PackRepository(ctx).also { it.ensureDefaultFilesAndLoad() }
        val packs = repo.getAllPacks()
        val gifts = packs.flatMap { it.gifts }
        val withKw = gifts.count { repo.keywordOf(it) != null }
        report("## 키워드 마크 점검")
        report("- 테마팩 기프트 ${gifts.size}개 중 키워드 찾음 $withKw")
        report("- 등급 찾음 ${gifts.count { repo.tierOf(it) != null }}, 분포 ${gifts.groupingBy { repo.tierOf(it) }.eachCount()}")
        val sample = gifts.first { repo.keywordOf(it) != null }
        report("- 표본: ${sample.name} → ${repo.keywordOf(sample)} ${repo.tierOf(sample)}등급")

        val density = ctx.resources.displayMetrics.density
        val size = (54 * density).toInt()
        val outDir = File(ctx.getExternalFilesDir(null), "recognition-report/ocr").also { it.mkdirs() }

        inst.runOnMainSync {
            // 루트 만들기 칸
            val wiz = FrameLayout(ctx).apply { background = ChamferFillDrawable(density, Color.TRANSPARENT) }
            wiz.addView(ImageView(ctx).apply { setBackgroundColor(Color.DKGRAY) },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            LimbusButtonEffects.attachFlameEffectToView(wiz, 4 * density)
            val frame = IdentityFrameDrawable(density, fillCorners = false)
            wiz.foreground = wiz.foreground?.let { LayerDrawable(arrayOf(it, frame)) } ?: frame
            KeywordMark.attach(wiz, repo.keywordOf(sample))
            TierMark.attach(wiz, repo.tierOf(sample))
            measureAndCheck("루트 만들기 칸", wiz, size, outDir)

            // 기록 칸
            val rec = ImageView(ctx).apply {
                setBackgroundColor(Color.DKGRAY)
                foreground = IdentityFrameDrawable(density, fillCorners = false)
            }
            KeywordMark.attach(rec, repo.keywordOf(sample))
            TierMark.attach(rec, repo.tierOf(sample))
            measureAndCheck("기록 칸", rec, size, outDir)
        }
    }

    private fun measureAndCheck(label: String, v: View, size: Int, outDir: File) {
        val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        v.measure(spec, spec)
        v.layout(0, 0, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        var colored = 0
        val from = (size * 0.64f).toInt()
        for (y in from until size) for (x in from until size) {
            val c = bmp.getPixel(x, y)
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            if (maxOf(r, g, b) - minOf(r, g, b) > 60) colored++
        }
        var tierPx = 0
        for (y in 0 until size / 2) for (x in 0 until size / 2) {
            val c = bmp.getPixel(x, y)
            if (Color.red(c) > 200 && Color.green(c) > 130 && Color.blue(c) < 90) tierPx++
        }
        report("- $label: 왼쪽 위 등급 숫자 픽셀 $tierPx")
        report("- $label: 오른쪽 아래 색 픽셀 $colored, foreground=${v.foreground?.javaClass?.simpleName}")
        File(outDir, "kw_${label.replace(' ', '_')}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
