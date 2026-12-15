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
     * 5~15층에서 이 층에 둔 팩. 루트 마법사가 묶음에서 고른 순서대로 5층, 6층… 을 붙여
     * 저장하므로 그 순서가 곧 추천 층이다. 게임은 팩을 무작위로 띄우니 꼭 지켜지지는
     * 않는다. 화면에 있고 이번 판에 아직 안 들어갔을 때만 이 팩 하나로 좁힌다.
     * 1~4층은 원래 층마다 한 팩이라 null.
     */
    fun focusPackId(
        floors: List<FloorPlan>,
        floor: Int?,
        visible: Collection<String>,
        visited: Collection<String>
    ): String? {
        if (floor == null || floor !in 5..15) return null
        val id = floors.firstOrNull { it.floor == floor && it.packId.isNotBlank() }?.packId ?: return null
        return id.takeIf { it in visible && it !in visited }
    }

    /**
     * 왼쪽 위에 이름으로 띄울 팩. 그 층에 둔 팩 하나만이다(5~15층은 묶음에서 고른 순서가
     * 층). 묶음 전체를 이으면 이름이 너무 길어진다. 5~15층에서 그 팩을 이번 판 앞 층에서
     * 이미 골랐으면([visited]) 다시 나오지 않으므로 띄우지 않는다.
     */
    fun labelPackIds(floors: List<FloorPlan>, floor: Int?, visited: Collection<String>): List<String> {
        if (floor == null || floor !in 1..15) return emptyList()
        val id = floors.firstOrNull { it.floor == floor && it.packId.isNotBlank() }?.packId
            ?: return emptyList()
        if (floor >= 5 && id in visited) return emptyList()
        return listOf(id)
    }
}
