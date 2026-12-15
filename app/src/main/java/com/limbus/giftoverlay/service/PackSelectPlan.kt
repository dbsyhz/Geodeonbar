package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.FloorPlan

/**
 * 테마팩 선택 화면에서 루트가 고르라고 한 팩.
 *
 * 1~4층은 층마다 한 팩이다. 5~10층, 11~15층은 루트에 묶음으로 담겨 있고 어느 층에서
 * 고를지는 정하지 않는다. 그래서 그 묶음 전체를 보되, 이번 판에 이미 들어간 팩은 뺀다.
 */
object PackSelectPlan {

    /** 이 층의 선택 화면에서 노리는 팩. 루트 순서 그대로, 겹치지 않게. */
    fun plannedPackIds(floors: List<FloorPlan>, floor: Int?): List<String> {
        val range = when (floor) {
            null -> return emptyList()
            in 1..4 -> floor..floor
            in 5..10 -> 5..10
            in 11..15 -> 11..15
            else -> return emptyList()
        }
        return floors.filter { it.floor in range && it.packId.isNotBlank() }
            .sortedBy { it.floor }
            .map { it.packId }
            .distinct()
    }

    /**
     * 왼쪽 위에 이름으로 띄울 팩. [plannedPackIds] 에서 이번 판 앞 층에 이미 들어간
     * 팩([visited])을 뺀다. 1~4층은 층마다 정해져 있어 빼지 않는다.
     */
    fun labelPackIds(floors: List<FloorPlan>, floor: Int?, visited: Collection<String>): List<String> {
        val planned = plannedPackIds(floors, floor)
        if (floor == null || floor <= 4) return planned
        return planned.filter { it !in visited }
    }
}
