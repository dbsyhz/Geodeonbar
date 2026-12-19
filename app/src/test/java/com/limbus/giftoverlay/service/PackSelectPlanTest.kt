package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.FloorPlan
import org.junit.Assert.assertEquals
import org.junit.Test

class PackSelectPlanTest {

    private val route = listOf(
        FloorPlan(2, "b"), FloorPlan(1, "a"), FloorPlan(3, "c"), FloorPlan(4, "d"), FloorPlan(5, "e"),
        FloorPlan(6, "m1"), FloorPlan(7, "m2"), FloorPlan(8, "m3"),
        FloorPlan(11, "x1"), FloorPlan(12, "x2")
    )

    @Test
    fun `1~5층은 그 층 팩 하나`() {
        assertEquals(listOf("a"), PackSelectPlan.plannedPackIds(route, 1))
        assertEquals(listOf("e"), PackSelectPlan.plannedPackIds(route, 5))
    }

    @Test
    fun `6~10층과 11~15층은 묶음 전체`() {
        assertEquals(listOf("m1", "m2", "m3"), PackSelectPlan.plannedPackIds(route, 9))
        assertEquals(listOf("x1", "x2"), PackSelectPlan.plannedPackIds(route, 15))
    }

    @Test
    fun `층을 모르거나 루트에 없으면 비운다`() {
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(route, null))
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(route, 16))
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(listOf(FloorPlan(1, "")), 1))
    }

    @Test
    fun `안 들어간 묶음 팩 중 화면에 뜬 첫 팩으로 좁힌다`() {
        assertEquals("m2", PackSelectPlan.focusPackId(route, 7, listOf("m1", "m2", "q"), setOf("m1")))
        assertEquals("x1", PackSelectPlan.focusPackId(route, 11, listOf("x1"), emptySet()))
        // 순서를 건너뛰었다: 6층에 m3 를 골랐고 7층 화면에 m1 이 떴다
        assertEquals("m1", PackSelectPlan.focusPackId(route, 7, listOf("m1", "q"), setOf("m3")))
        // 8층인데 m3 는 안 떴고 m1 이 떴다 → m1
        assertEquals("m1", PackSelectPlan.focusPackId(route, 8, listOf("m1", "q"), emptySet()))
        // 묶음이 3개라도 9층에서 남은 팩이 뜨면 그것
        assertEquals("m2", PackSelectPlan.focusPackId(route, 9, listOf("m2"), setOf("m1", "m3")))
    }

    @Test
    fun `묶음 팩이 안 떴거나 다 들어갔으면 좁히지 않는다`() {
        assertEquals(null, PackSelectPlan.focusPackId(route, 8, listOf("q", "r"), emptySet()))
        assertEquals(null, PackSelectPlan.focusPackId(route, 9, listOf("m1"), setOf("m1", "m2", "m3")))
        // 1~5층은 원래 한 팩
        assertEquals(null, PackSelectPlan.focusPackId(route, 5, listOf("e"), emptySet()))
    }

    @Test
    fun `이름은 좁힌 팩, 없으면 다음 차례 팩`() {
        assertEquals(listOf("e"), PackSelectPlan.labelPackIds(route, 5, emptyList(), emptySet()))
        assertEquals(listOf("m3"), PackSelectPlan.labelPackIds(route, 8, listOf("m3"), setOf("a", "m2")))
        // 화면에 묶음 팩이 없으면 안 들어간 다음 차례(m1)를 띄운다
        assertEquals(listOf("m1"), PackSelectPlan.labelPackIds(route, 8, listOf("q"), emptySet()))
        // 7층에 m2 를 이미 골랐어도 남은 팩이 있으면 띄운다
        assertEquals(listOf("m1"), PackSelectPlan.labelPackIds(route, 7, listOf("m1"), setOf("m2")))
        // 묶음을 다 지나갔으면 비운다
        assertEquals(emptyList<String>(), PackSelectPlan.labelPackIds(route, 9, listOf("q"), setOf("m1", "m2", "m3")))
    }

    @Test
    fun `1~5층 이름은 들어간 적 있어도 그대로`() {
        assertEquals(listOf("b"), PackSelectPlan.labelPackIds(route, 2, emptyList(), setOf("b")))
    }
}
