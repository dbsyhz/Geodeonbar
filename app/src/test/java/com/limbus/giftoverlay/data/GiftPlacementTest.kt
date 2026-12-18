package com.limbus.giftoverlay.data

import com.limbus.giftoverlay.model.FloorEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class GiftPlacementTest {

    // 원본 '시간살인시간' 과 복각 '시간살인시간 BokGak' 이 같은 기프트를 갖는다.
    private val original = "pack_original"
    private val bokgak = "pack_bokgak"
    private val other = "pack_other"
    private val owners = mapOf(
        "gift_clock" to setOf(original, bokgak),   // 빛바랜 시계 케이스
        "gift_bokonly" to setOf(bokgak),
        "gift_other" to setOf(other)
    )
    private val ownersOf: (String) -> Set<String> = { owners[it].orEmpty() }

    @Test fun sharedGiftOnBokgakFloorStaysHere() {
        // 예전에는 주인을 원본 하나로 보고, 원본 층이 없어서 버렸다.
        val floors = listOf(FloorEntry(6, other), FloorEntry(7, bokgak))
        val placed = GiftPlacement.place(floors, 7, bokgak, listOf("gift_clock", "gift_bokonly"), ownersOf)
        assertEquals(mapOf(7 to listOf("gift_clock", "gift_bokonly")), placed)
    }

    @Test fun earlierFloorGiftGoesBackToItsFloor() {
        val floors = listOf(FloorEntry(6, other), FloorEntry(7, bokgak))
        val placed = GiftPlacement.place(floors, 7, bokgak, listOf("gift_other"), ownersOf)
        assertEquals(mapOf(6 to listOf("gift_other")), placed)
    }

    @Test fun commonGiftGoesHere() {
        val placed = GiftPlacement.place(emptyList(), 3, other, listOf("gift_common"), ownersOf)
        assertEquals(mapOf(3 to listOf("gift_common")), placed)
    }

    @Test fun unknownPackLooksBackFirst() {
        val floors = listOf(FloorEntry(6, other), FloorEntry(7, null))
        val placed = GiftPlacement.place(floors, 7, null, listOf("gift_other", "gift_bokonly"), ownersOf)
        assertEquals(mapOf(6 to listOf("gift_other"), 7 to listOf("gift_bokonly")), placed)
    }

    @Test fun uniqueGiftFromUnplayedPackIsDropped() {
        // 이번 판에 지나온 어느 팩에서도 나올 수 없는 고유 기프트는 오대조로 보고 적지 않는다.
        val floors = listOf(FloorEntry(1, other))
        val placed = GiftPlacement.place(floors, 2, bokgak, listOf("gift_unplayed", "gift_bokonly"), { owners[it] ?: setOf("pack_x") })
        assertEquals(mapOf(2 to listOf("gift_bokonly")), placed)
    }

    @Test fun unknownCurrentPackKeepsUnplayedGiftHere() {
        // 지금 층 팩을 아직 못 읽었으면 가릴 수 없으니 지금 층에 둔다.
        val placed = GiftPlacement.place(listOf(FloorEntry(1, other)), 2, null, listOf("gift_unplayed"), { setOf("pack_x") })
        assertEquals(mapOf(2 to listOf("gift_unplayed")), placed)
    }
}
