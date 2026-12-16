package com.limbus.giftoverlay.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunRecordTest {

    private fun endedAt(vararg floors: Int, flag: Boolean = false) = RunRecord(
        id = "r", title = "t", routeName = "r", startedAtEpochMs = 0L, elapsedMs = 0L,
        cleared = flag, floors = floors.map { FloorEntry(it) }
    )

    @Test
    fun `5층 10층 15층에서 끝나면 클리어`() {
        assertTrue(endedAt(1, 2, 3, 4, 5).clearedByFloor())
        assertTrue(endedAt(*(1..10).toList().toIntArray()).clearedByFloor())
        assertTrue(endedAt(*(1..15).toList().toIntArray()).clearedByFloor())
    }

    @Test
    fun `그 밖의 층에서 끝나면 중단`() {
        for (last in listOf(1, 2, 3, 4, 6, 7, 8, 9, 11, 12, 13, 14)) {
            assertFalse("${last}층", endedAt(*(1..last).toList().toIntArray()).clearedByFloor())
        }
    }

    @Test
    fun `끝나는 화면을 봤어도 2층에서 끝났으면 중단`() {
        assertFalse(endedAt(1, 2, flag = true).clearedByFloor())
    }

    @Test
    fun `층이 없으면 중단`() {
        assertFalse(endedAt().clearedByFloor())
    }

    @Test
    fun `랩도 시분초`() {
        assertEquals("LAP : 00:03:27", RunRecord.formatLap(207_000L))
        assertEquals("LAP : 01:02:03", RunRecord.formatLap(3_723_000L))
    }

    @Test
    fun `총 소요시간은 언제나 시분초`() {
        assertEquals("00:16:19", RunRecord.formatTotal(979_000L))
        assertEquals("01:02:03", RunRecord.formatTotal(3_723_000L))
        assertEquals("12:00:00", RunRecord.formatTotal(43_200_000L))
    }

    @Test
    fun `잔영은 기록에서 뺀다`() {
        val r = endedAt(3).copy(floors = listOf(FloorEntry(3, giftIds = listOf("g9991", "abc", "g9995"))))
        assertEquals(listOf("abc"), r.withoutUnrecorded().floors.single().giftIds)
        assertEquals(1, r.withoutUnrecorded().totalGiftCount())
    }
}
