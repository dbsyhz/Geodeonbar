package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.FloorPlan

/**
 * 테마팩 선택 화면에서 루트가 고르라고 한 팩.
 *
 * 1~5층은 층마다 한 팩이다. 6~10층, 11~15층은 루트에 묶음으로 담기고, 묶음에서 고른
 * 순서가 추천 층이다(6층, 7층…). 게임은 팩을 무작위로 띄우므로 순서는 추천일 뿐이다.
 */
object PackSelectPlan {

    /** 이 층의 선택 화면에서 노리는 팩. 루트 순서 그대로, 겹치지 않게. */
    fun plannedPackIds(floors: List<FloorPlan>, floor: Int?): List<String> {
        val range = when (floor) {
            null -> return emptyList()
            in 1..5 -> floor..floor
            in 6..10 -> 6..10
            in 11..15 -> 11..15
            else -> return emptyList()
        }
        return floors.filter { it.floor in range && it.packId.isNotBlank() }
            .sortedBy { it.floor }
            .map { it.packId }
            .distinct()
    }

    /**
     * 6~15층에서 이번에 고를 팩. 묶음에서 고른 순서(추천 층)를 따르되, 이번 판에 아직 안
     * 들어간 팩 가운데 화면에 뜬 첫 팩이다. 게임은 팩을 무작위로 띄우고 사용자도 순서를
     * 건너뛰므로, 그 층 번호의 팩만 보면 중간 층에서 아무것도 안 떴다(제보 12/19: 7층에
     * 9층 팩을 고르면 9층에 이름·테두리가 사라지고, 묶음이 5개보다 적으면 뒤 층은 늘 비었다).
     * 1~5층은 원래 층마다 한 팩이라 null.
     */
    fun focusPackId(
        floors: List<FloorPlan>,
        floor: Int?,
        visible: Collection<String>,
        visited: Collection<String>
    ): String? {
        if (floor == null || floor !in 6..15) return null
        return plannedPackIds(floors, floor).firstOrNull { it !in visited && it in visible }
    }

    /**
     * 왼쪽 위에 이름으로 띄울 팩 하나. 1~5층은 그 층 팩. 6~15층은 [focusPackId] 가 있으면
     * 그것, 화면에 묶음 팩이 하나도 없으면 아직 안 들어간 다음 차례 팩(새로고침할지 보라고).
     * 묶음을 다 지나갔으면 비운다.
     */
    fun labelPackIds(
        floors: List<FloorPlan>,
        floor: Int?,
        visible: Collection<String>,
        visited: Collection<String>
    ): List<String> {
        if (floor == null || floor !in 1..15) return emptyList()
        if (floor <= 5) {
            return listOfNotNull(floors.firstOrNull { it.floor == floor && it.packId.isNotBlank() }?.packId)
        }
        val next = focusPackId(floors, floor, visible, visited)
            ?: plannedPackIds(floors, floor).firstOrNull { it !in visited }
        return listOfNotNull(next)
    }
}
