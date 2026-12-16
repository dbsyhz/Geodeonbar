package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.service.DeckGridChoice.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class DeckGridChoiceTest {

    /** 화면 순서를 따라가며 마지막으로 받은 프레임 이름을 돌려준다. (이름, 밝기, 멈춤) */
    private fun lastTaken(vararg frames: Triple<String, Int, Boolean>): String? {
        var taken: String? = null
        var takenStill = false
        for ((name, luma, still) in frames) {
            if (DeckGridChoice.decide(luma, still, taken != null, takenStill) == Verdict.TAKE) {
                taken = name
                takenStill = still
            }
        }
        return taken
    }

    @Test
    fun `어두운 프리셋으로 바꾸면 그게 남는다`() {
        // 밝은 프리셋을 먼저 보고, 어두운 엄지 프리셋으로 넘겼다
        val got = lastTaken(
            Triple("밝은 덱 들어오는 중", 20, false),
            Triple("밝은 덱", 60, true),
            Triple("넘기는 중", 45, false),
            Triple("어두운 엄지 덱", 35, true)
        )
        assertEquals("어두운 엄지 덱", got)
    }

    @Test
    fun `확인창이 덮인 프레임은 받지 않는다`() {
        val got = lastTaken(
            Triple("엄지 덱", 38, true),
            Triple("확인창", 140, true)
        )
        assertEquals("엄지 덱", got)
    }

    @Test
    fun `멈춘 그림이 있으면 움직이는 프레임은 받지 않는다`() {
        val got = lastTaken(
            Triple("엄지 덱", 38, true),
            Triple("나가는 중", 10, false)
        )
        assertEquals("엄지 덱", got)
    }

    @Test
    fun `멈춘 프레임이 없으면 움직이는 것이라도 받는다`() {
        val got = lastTaken(
            Triple("들어오는 중 1", 10, false),
            Triple("들어오는 중 2", 30, false)
        )
        assertEquals("들어오는 중 2", got)
    }
}
