package com.limbus.giftoverlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limbus.giftoverlay.data.NameMatcher
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.ocr.ScreenAnalyzer
import com.limbus.giftoverlay.util.ScreenLayoutCalculator
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 획득 팝업 그림과 아이콘 파일을 겹쳐 보는 점수. 맞는 기프트는 대부분 기준을 넘고, 이름이
 * 비슷해서 헷갈릴 만한 다른 기프트는 하나도 넘지 않아야 한다. 결과는 logcat GDB_REPORT.
 */
@RunWith(AndroidJUnit4::class)
class PopupArtTest {

    private fun report(line: String) = Log.i("GDB_REPORT", line)

    @Test
    fun popupArt() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val repo = PackRepository(inst.targetContext).also { it.ensureDefaultFilesAndLoad() }
        val all = repo.allGiftsForNameMatch()
        val labels = JSONObject(
            inst.context.assets.open("testdata/labels.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        ).getJSONArray("cases")
        report("## 획득 팝업 그림 겹쳐 보기 (기준 ${ScreenAnalyzer.POPUP_ART_MIN})")
        var total = 0
        var passed = 0
        val wrong = mutableListOf<String>()
        for (i in 0 until labels.length()) {
            val c = labels.getJSONObject(i)
            val file = c.getString("file")
            val name = c.optString("acquire", "")
            // 이벤트 보상 화면은 팝업이 아니다
            if (name.isEmpty() || "event_reward" in file) continue
            val gift = all.first { it.name == name }
            val bmp = inst.context.assets.open("testdata/images/$file").use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })!!
            }
            val art = ScreenLayoutCalculator.computeOcrRois(bmp.width, bmp.height).acquireIconArt
            val t0 = System.nanoTime()
            val score = repo.popupArtScore(bmp, art, gift.id)
            val ms = (System.nanoTime() - t0) / 1_000_000
            total++
            if (score != null && score >= ScreenAnalyzer.POPUP_ART_MIN) passed++
            // 이름이 가장 비슷한 것들과, 골고루 뽑은 다른 것들
            val key = NameMatcher.normalize(name)
            val others = all.filter { it.name != name }
            val rivals = others.sortedBy { NameMatcher.levenshtein(NameMatcher.normalize(it.name), key) }.take(12) +
                others.filterIndexed { n, _ -> n % 20 == i % 20 }
            val worst = rivals.mapNotNull { g -> repo.popupArtScore(bmp, art, g.id)?.let { it to g.name } }
                .maxByOrNull { it.first }
            report("- $file $name ${"%.3f".format(score ?: -1f)} (${ms}ms) · 다른 것 최고 " +
                "${"%.3f".format(worst?.first ?: -1f)} ${worst?.second}")
            // 잔영은 기록하지 않고, 그림이 원래 거의 같다
            if (worst != null && worst.first >= ScreenAnalyzer.POPUP_ART_MIN && "잔영" !in name) {
                wrong += "$name → ${worst.second}"
            }
            bmp.recycle()
        }
        report("맞는 기프트 $passed/$total 통과 · 다른 기프트가 넘은 것 ${wrong.size}개 $wrong")
        assertTrue("다른 기프트가 기준을 넘음: $wrong", wrong.isEmpty())
        assertTrue("맞는 기프트가 너무 적게 넘음: $passed/$total", passed * 10 >= total * 6)
    }
}
