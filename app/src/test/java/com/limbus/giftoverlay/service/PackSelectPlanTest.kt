package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.FloorPlan
import org.junit.Assert.assertEquals
import org.junit.Test

class PackSelectPlanTest {

    private val route = listOf(
        FloorPlan(2, "b"), FloorPlan(1, "a"), FloorPlan(3, "c"), FloorPlan(4, "d"),
        FloorPlan(5, "m1"), FloorPlan(6, "m2"), FloorPlan(7, "m3"),
        FloorPlan(11, "x1"), FloorPlan(12, "x2")
    )

    @Test
    fun `1~4층은 그 층 팩 하나`() {
        assertEquals(listOf("a"), PackSelectPlan.plannedPackIds(route, 1))
        assertEquals(listOf("d"), PackSelectPlan.plannedPackIds(route, 4))
    }

    @Test
    fun `5~10층과 11~15층은 묶음 전체`() {
        assertEquals(listOf("m1", "m2", "m3"), PackSelectPlan.plannedPackIds(route, 8))
        assertEquals(listOf("x1", "x2"), PackSelectPlan.plannedPackIds(route, 15))
    }

    @Test
    fun `층을 모르거나 루트에 없으면 비운다`() {
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(route, null))
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(route, 16))
        assertEquals(emptyList<String>(), PackSelectPlan.plannedPackIds(listOf(FloorPlan(1, "")), 1))
    }

    @Test
    fun `이름은 그 층에 둔 팩 하나만`() {
        assertEquals(listOf("m3"), PackSelectPlan.labelPackIds(route, 7, setOf("a", "m2")))
        assertEquals(listOf("x2"), PackSelectPlan.labelPackIds(route, 12, emptySet()))
        // 8층에는 둔 팩이 없다(묶음이 3개)
        assertEquals(emptyList<String>(), PackSelectPlan.labelPackIds(route, 8, emptySet()))
    }

    @Test
    fun `5층 이상에서 그 층 팩을 이미 골랐으면 띄우지 않는다`() {
        assertEquals(emptyList<String>(), PackSelectPlan.labelPackIds(route, 6, setOf("m2")))
    }

    @Test
    fun `그 층 팩이 화면에 있으면 그 팩 하나로 좁힌다`() {
        assertEquals("m2", PackSelectPlan.focusPackId(route, 6, listOf("m1", "m2", "q"), setOf("m1")))
        assertEquals("x1", PackSelectPlan.focusPackId(route, 11, listOf("x1"), emptySet()))
    }

    @Test
    fun `그 층 팩이 없거나 이미 들어갔으면 좁히지 않는다`() {
        // 7층 팩 m3 가 안 떴다
        assertEquals(null, PackSelectPlan.focusPackId(route, 7, listOf("m1", "m2"), emptySet()))
        // 6층 팩 m2 를 5층에서 이미 골랐다
        assertEquals(null, PackSelectPlan.focusPackId(route, 6, listOf("m2"), setOf("m2")))
        // 8층에는 둔 팩이 없다(묶음이 3개)
        assertEquals(null, PackSelectPlan.focusPackId(route, 8, listOf("m1"), emptySet()))
        // 1~4층은 원래 한 팩
        assertEquals(null, PackSelectPlan.focusPackId(route, 2, listOf("b"), emptySet()))
    }

    @Test
    fun `1~4층 이름은 들어간 적 있어도 그대로`() {
        assertEquals(listOf("b"), PackSelectPlan.labelPackIds(route, 2, setOf("b")))
    }
}
