package com.limbus.giftoverlay.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** 팩 선택 화면에서 카드가 놓인 칸 찾기. 2340x1080 실측 좌표(카드 간격 384). */
class PackGridTest {

    private val five = listOf(402f, 786f, 1170f, 1554f, 1938f)
    private val drag = 120f // 왼쪽 끝 '드래그' 글자

    private fun columns(seen: List<Float>, half: Boolean) =
        ScreenLayoutCalculator.packCardCentersPx(seen, 2340, 1080, half).map { Math.round(it).toFloat() }

    @Test fun dragLabelIsNotACard() {
        assertEquals(five, columns(five + drag, false))
        assertEquals(five.subList(1, 4), columns(five.subList(1, 4) + drag, false))
        val four = listOf(594f, 978f, 1362f, 1746f)
        assertEquals(four, columns(four + drag, true))
    }

    @Test fun unreadCardIsFilledInBySymmetry() {
        // 한쪽 끝 글자만 보여도 반대쪽 끝까지 카드가 있다
        assertEquals(five, columns(listOf(402f, 1170f), false))
        assertEquals(emptyList<Float>(), columns(listOf(drag), false))
    }

    @Test fun foldScreen() {
        // 2184x1968: 다섯 장이 화면 폭에 꽉 찬다
        val c = ScreenLayoutCalculator.packCardCentersPx(listOf(218f, 1092f), 2184, 1968, false)
        assertEquals(5, c.size)
    }
}
