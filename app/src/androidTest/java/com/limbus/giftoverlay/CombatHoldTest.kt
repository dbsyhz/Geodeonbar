package com.limbus.giftoverlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.ocr.ScreenAnalyzer
import com.limbus.giftoverlay.ocr.ScreenAnalyzer.ScreenKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 전투 중 OCR 쉬기를 본다. 전투 화면을 한 번 OCR 로 알아본 뒤 같은 화면은 OCR 없이 전투로
 * 넘기고, 다른 화면(지도·획득 팝업·보상·연출)이 오면 반드시 끝까지 본다. 결과는 logcat GDB_REPORT.
 */
@RunWith(AndroidJUnit4::class)
class CombatHoldTest {

    private fun report(line: String) = Log.i("GDB_REPORT", line)

    @Test
    fun hold() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val repo = PackRepository(inst.targetContext).also { it.ensureDefaultFilesAndLoad() }
        val analyzer = ScreenAnalyzer(repo)
        fun load(name: String): Bitmap = inst.context.assets.open("testdata/images/$name").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })!!
        }
        fun run(name: String) = runBlocking {
            analyzer.analyzeFrame(load(name), 0, 0, skipObsCheck = true, difficulty = Difficulty.UNKNOWN)
        }
        report("## 전투 중 OCR 쉬기")
        val fails = mutableListOf<String>()
        fun check(label: String, ok: Boolean, detail: String) {
            report("- ${if (ok) "통과" else "실패"} $label · $detail")
            if (!ok) fails += label
        }
        val first = run("014_combat_phone.jpg")
        check("전투 첫 장은 OCR 로 확인", first.screen == ScreenKind.COMBAT && first.ocrCalls > 0,
            "${first.screen} OCR ${first.ocrCalls}번")
        val again = run("014_combat_phone.jpg")
        check("같은 전투 화면은 OCR 없이 전투", again.screen == ScreenKind.COMBAT && again.ocrCalls == 0,
            "${again.screen} OCR ${again.ocrCalls}번 '${again.debugSummary}'")
        // 전투가 이어지는 중이라 가정하고 다른 화면을 넣는다. 하나도 전투로 넘기면 안 된다.
        val others = listOf(
            "011_combat_phone.jpg" to null,                    // WAVE 연출(장식 없음): 끝까지 본다
            "001_map_phone.jpg" to ScreenKind.DUNGEON_MAP,
            "002_acquire_phone.jpg" to ScreenKind.GIFT_ACQUIRE,
            "020_reward_phone.jpg" to ScreenKind.REWARD_SELECT
        )
        for ((name, want) in others) {
            run("014_combat_phone.jpg")    // 떠 둔 그림을 다시 만든다
            val r = run(name)
            val notHeld = r.debugSummary != "전투 중 (OCR 쉼)"
            check("$name 은 쉬지 않음", notHeld && (want == null || r.screen == want),
                "${r.screen} OCR ${r.ocrCalls}번 '${r.debugSummary.take(60)}'")
        }
        // 상점도 같은 식
        val shop1 = run("034_shop_phone.jpg")
        check("상점 첫 장은 OCR 로 확인", shop1.screen == ScreenKind.SHOP_OR_REST && shop1.ocrCalls > 0, "${shop1.screen} OCR ${shop1.ocrCalls}번")
        val shop2 = run("034_shop_phone.jpg")
        check("같은 상점 화면은 OCR 없이 상점", shop2.screen == ScreenKind.SHOP_OR_REST && shop2.ocrCalls == 0,
            "${shop2.screen} OCR ${shop2.ocrCalls}번 '${shop2.debugSummary}'")
        for ((name, want) in listOf("005_owned_phone.jpg" to ScreenKind.OWNED_LIST, "002_acquire_phone.jpg" to ScreenKind.GIFT_ACQUIRE,
                "001_map_phone.jpg" to ScreenKind.DUNGEON_MAP, "035_shop_phone.jpg" to ScreenKind.SHOP_OR_REST)) {
            run("034_shop_phone.jpg")
            val r = run(name)
            check("상점 뒤 $name 은 쉬지 않음", !r.debugSummary.contains("OCR 쉼") || name == "035_shop_phone.jpg",
                "${r.screen} OCR ${r.ocrCalls}번 '${r.debugSummary.take(60)}'")
            check("상점 뒤 $name 판정", r.screen == want, "${r.screen}")
        }
        report("- 결과: ${if (fails.isEmpty()) "모두 통과" else "실패 ${fails.size}개: ${fails.joinToString()}"}")
        assertTrue(fails.joinToString(), fails.isEmpty())
    }
}
