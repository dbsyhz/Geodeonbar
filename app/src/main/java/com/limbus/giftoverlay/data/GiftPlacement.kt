package com.limbus.giftoverlay.data

import com.limbus.giftoverlay.model.FloorEntry

/**
 * 새로 먹은 기프트를 기록의 어느 층에 적을지 정한다. 안드로이드에 기대지 않아 단위 테스트로 검사한다.
 *
 * 같은 기프트가 여러 팩에 들어 있다(원본과 복각, 여러 팩에 나오는 기프트. 211개 중 61개).
 * 예전에는 기프트마다 packs.json 에서 처음 나오는 팩 하나만 주인으로 보고, 그 팩을 쓴 층이
 * 없으면 오독으로 여겨 버렸다. 그래서 복각팩 층에서 먹은 원본 공용 기프트가 기록에서 사라졌다.
 *
 * 순서:
 *  1. 어느 팩에도 없는 기프트(공용), 지금 층 팩에 들어 있는 기프트 → 지금 층
 *  2. 지나온 층 중 그 기프트가 들어 있는 팩을 쓴 층이 있으면 → 그중 가장 최근 층
 *     (보유 목록 동기화가 이전 층 것을 함께 돌려줄 때 제 층으로 보낸다. 지금 층 팩을
 *     아직 못 읽었을 때도 이쪽을 먼저 본다)
 *  3. 그래도 없으면 → 버린다. 테마팩 고유 기프트는 그 팩에서만 나오므로, 이번 판에
 *     지나온 어느 팩에도 없는 고유 기프트는 오대조다(사용자 결정). 단, 지금 층 팩을 아직
 *     못 읽었으면 가릴 수 없으니 지금 층에 둔다. 히든 팩에서만 나오는 기프트([neverDrop])도
 *     지금 층에 둔다. 히든 팩은 이름을 못 읽으면 루트에 짜 둔 다른 팩으로 남기 때문이다.
 */
object GiftPlacement {

    fun place(
        floors: List<FloorEntry>,
        currentFloor: Int,
        currentPackId: String?,
        giftIds: Collection<String>,
        ownersOf: (String) -> Set<String>,
        neverDrop: (String) -> Boolean = { false }
    ): Map<Int, List<String>> {
        val out = LinkedHashMap<Int, MutableList<String>>()
        for (giftId in giftIds) {
            val owners = ownersOf(giftId)
            val floor = if (owners.isEmpty() || currentPackId in owners) {
                currentFloor
            } else {
                floors.filter { it.floor != currentFloor && it.packId in owners }
                    .maxByOrNull { it.floor }?.floor
                    ?: if (currentPackId == null || neverDrop(giftId)) currentFloor else null
            }
            if (floor != null) out.getOrPut(floor) { mutableListOf() }.add(giftId)
        }
        return out
    }
}
