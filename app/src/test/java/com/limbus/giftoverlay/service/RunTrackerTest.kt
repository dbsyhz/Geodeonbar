package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.ocr.ScreenAnalyzer.ScreenKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunTrackerTest {

    // pack_n 은 노말에서만, pack_h 는 하드에서만 그 층에 나온다고 친다.
    private val tracker = RunTracker { packId, _ ->
        when (packId) {
            "pack_n" -> Difficulty.NORMAL
            "pack_h" -> Difficulty.HARD
            else -> Difficulty.UNKNOWN
        }
    }
    private val plan = RunTracker.Plan(floorPacks = mapOf(1 to "pack_a", 2 to "pack_b", 3 to "pack_c"))

    private fun see(
        screen: ScreenKind,
        gifts: List<String> = emptyList(),
        floor: Int? = null,
        pack: String? = null,
        p: RunTracker.Plan = plan
    ) = tracker.apply(screen, gifts, floor, pack, p)

    private fun startRun(p: RunTracker.Plan = plan) = see(ScreenKind.PACK_SELECT, floor = 1, p = p)

    @Test fun runStartsOnceOnFirstPackSelect() {
        assertTrue(startRun().runStarted)
        assertFalse(startRun().runStarted)   // 같은 화면이 매 프레임 잡힌다
        assertTrue(tracker.runOpen)
    }

    @Test fun observedPackGiftsAreOwnedFromStart() {
        startRun(plan.copy(hasObservedGifts = true, observedPackGiftIds = setOf("gift_obs")))
        assertEquals(setOf("gift_obs"), tracker.state.acquiredGiftIds)
        // 관측 결과 창을 다시 읽은 것은 버린다
        val u = see(ScreenKind.START_OBSERVE, gifts = listOf("gift_misread"),
            p = plan.copy(hasObservedGifts = true))
        assertTrue(u.newGiftIds.isEmpty())
    }

    @Test fun mapSetsFloorAndPack() {
        startRun()
        val u = see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_x")
        assertTrue(u.floorOrPackChanged)
        assertEquals(1, tracker.state.currentFloor)
        assertEquals("pack_x", tracker.state.currentPackId)
        assertTrue(tracker.overlayAllowed)
    }

    @Test fun packOcrMissKeepsPackOnSameFloor() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_x")
        val u = see(ScreenKind.DUNGEON_MAP, floor = 1, pack = null)
        assertFalse(u.floorOrPackChanged)
        assertEquals("pack_x", tracker.state.currentPackId)
    }

    @Test fun newFloorWithoutPackUsesPlannedPack() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_x")
        see(ScreenKind.DUNGEON_MAP, floor = 2, pack = null)
        assertEquals(2, tracker.state.currentFloor)
        assertEquals("pack_b", tracker.state.currentPackId)
    }

    @Test fun floorNeverGoesBack() {
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 3)   // 층은 테마팩 선택을 거쳐 오른다
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_c")
        see(ScreenKind.DUNGEON_MAP, floor = 2, pack = "pack_c")
        assertEquals(3, tracker.state.currentFloor)
    }

    @Test fun acquirePopupNeedsTwoReads() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        assertTrue(see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1")).newGiftIds.isEmpty())
        val u = see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        assertEquals(listOf("gift_1"), u.newGiftIds)
        assertEquals(1, u.giftFloor)
        assertEquals("pack_a", u.giftPackId)
        // 팝업이 닫혀도 두 번 받지 않는다
        assertTrue(see(ScreenKind.DUNGEON_MAP, floor = 1).newGiftIds.isEmpty())
    }

    @Test fun singleFuzzyReadIsDroppedWhenPopupCloses() {
        // 비슷하게만 맞은 한 번 읽기는 팝업이 닫혀도 받지 않는다(제보 '평등'→'담요')
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        assertTrue(see(ScreenKind.SHOP_OR_REST).newGiftIds.isEmpty())
        assertFalse("gift_1" in tracker.state.acquiredGiftIds)
    }

    @Test fun giftInfoWindowIsNotAcquisition() {
        // 정보 창은 아무것도 얻지 않고, 그 뒤에 진짜로 얻으면 그대로 받는다
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        see(ScreenKind.SHOP_OR_REST)
        repeat(10) { assertTrue(see(ScreenKind.GIFT_INFO).newGiftIds.isEmpty()) }
        assertTrue(tracker.overlayAllowed)
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        assertEquals(listOf("gift_1"), see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1")).newGiftIds)
    }

    @Test fun difficultySurvivesGiftAcquisition() {
        // 예전에는 획득 팝업이 닫힐 때마다 난이도 추정이 지워졌다
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 2)
        see(ScreenKind.DUNGEON_MAP, floor = 2, pack = "pack_h")
        tracker.updateDifficulty(plan)
        tracker.updateDifficulty(plan)
        assertEquals(Difficulty.HARD, tracker.difficulty)
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        see(ScreenKind.DUNGEON_MAP, floor = 2)
        assertEquals(Difficulty.HARD, tracker.difficulty)
    }

    @Test fun difficultyFromFloorAndPreset() {
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 6)
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "pack_x")
        tracker.updateDifficulty(plan)
        assertEquals(Difficulty.HARD, tracker.difficulty)

        val t2 = RunTracker { _, _ -> Difficulty.UNKNOWN }
        t2.updateDifficulty(plan.copy(difficulty = Difficulty.NORMAL))
        assertEquals(Difficulty.NORMAL, t2.difficulty)
    }

    @Test fun overlayStaysThroughEventCombatAndNodeButHidesOnBattleSetup() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        for (s in listOf(ScreenKind.NODE_ENTER, ScreenKind.EVENT_SCENE, ScreenKind.LOADING,
                ScreenKind.COMBAT, ScreenKind.GIFT_ACQUIRE, ScreenKind.GIFT_INFO, ScreenKind.OWNED_LIST)) {
            see(s)
            assertTrue("$s", tracker.overlayAllowed)
        }
        see(ScreenKind.BATTLE_SETUP)
        assertFalse(tracker.overlayAllowed)
        see(ScreenKind.REWARD_SELECT)
        assertTrue(tracker.overlayAllowed)
    }

    @Test fun unknownHidesOnlyAfterStreak() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        repeat(RunTracker.UNKNOWN_HIDE_STREAK - 1) { see(ScreenKind.UNKNOWN) }
        assertTrue(tracker.overlayAllowed)
        see(ScreenKind.UNKNOWN)
        assertFalse(tracker.overlayAllowed)
    }

    @Test fun runClearResetsEverything() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_1"))
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_1"))
        val u = see(ScreenKind.RUN_CLEAR)
        assertTrue(u.runCleared)
        assertTrue(u.hadRunData)
        assertNull(tracker.state.currentFloor)
        assertTrue(tracker.state.acquiredGiftIds.isEmpty())
        assertFalse(tracker.runOpen)
        assertTrue(startRun().runStarted)   // 다음 판
    }

    @Test fun packSelectFloorFollowsCurrentFloor() {
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 3)
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_c")
        assertEquals(4, see(ScreenKind.PACK_SELECT).packSelectFloor)
        assertEquals(3, tracker.state.currentFloor)   // 1층이 아니면 층을 지우지 않는다
    }

    private fun playUntilFloor3() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_c")
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_old"))
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_old"))
    }

    @Test fun abandonedRunClosesOnDeckThenObserve() {
        playUntilFloor3()
        see(ScreenKind.DECK_SELECT)
        assertTrue(tracker.pendingNewRun)
        val u = see(ScreenKind.START_OBSERVE, gifts = listOf("gift_new_obs"))
        assertTrue(u.runAbandoned)
        // 앞 판 기프트는 사라지고, 새 판 관측 기프트만 남는다(글자 맞춤이라 두 장째에 받는다)
        see(ScreenKind.START_OBSERVE, gifts = listOf("gift_new_obs"))
        assertEquals(setOf("gift_new_obs"), tracker.state.acquiredGiftIds)
        assertTrue(startRun().runStarted)
    }

    @Test fun abandonedRunClosesOnDeckThenFirstPackSelect() {
        playUntilFloor3()
        see(ScreenKind.DECK_SELECT)
        val u = startRun()
        assertTrue(u.runAbandoned)
        assertTrue(u.runStarted)
        assertTrue(tracker.state.acquiredGiftIds.isEmpty())
    }

    @Test fun firstPackSelectMisreadAloneDoesNotCloseRun() {
        playUntilFloor3()
        val u = startRun()   // '11층' 을 '1층' 으로 잘못 읽은 경우
        assertFalse(u.runAbandoned)
        assertFalse(u.runStarted)
        assertEquals(setOf("gift_old"), tracker.state.acquiredGiftIds)
    }

    @Test fun deckMisreadIsForgottenOnMap() {
        playUntilFloor3()
        see(ScreenKind.DECK_SELECT)
        see(ScreenKind.DUNGEON_MAP, floor = 3)
        assertFalse(tracker.pendingNewRun)
        assertFalse(startRun().runAbandoned)
        assertEquals(setOf("gift_old"), tracker.state.acquiredGiftIds)
    }

    @Test fun exactNameIsAcceptedOnFirstRead() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        val u = tracker.apply(ScreenKind.GIFT_ACQUIRE, listOf("gift_1"), null, null, plan, exactAcquired = listOf("gift_1"))
        assertEquals(listOf("gift_1"), u.newGiftIds)
        // 팝업이 닫혀도 다시 받지 않는다
        assertTrue(see(ScreenKind.DUNGEON_MAP, floor = 1).newGiftIds.isEmpty())
    }

    @Test fun fuzzyNameStillNeedsTwoReads() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        val u = tracker.apply(ScreenKind.GIFT_ACQUIRE, listOf("gift_1"), null, null, plan, exactAcquired = emptyList())
        assertTrue(u.newGiftIds.isEmpty())
    }

    @Test fun resumeConfirmsOnMapAtOrAboveLastFloor() {
        tracker.resume(setOf("gift_1", "g9001"), minFloor = 6)
        assertTrue(tracker.runOpen)
        assertFalse(see(ScreenKind.EVENT_SCENE).resumeConfirmed)   // 층을 모르는 화면은 기다린다
        val u = see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "pack_x")
        assertTrue(u.resumeConfirmed)
        assertEquals(6, tracker.state.currentFloor)
        assertEquals(setOf("gift_1", "g9001"), tracker.state.acquiredGiftIds)
        assertNull(tracker.resumeMinFloor)
    }

    @Test fun resumeRejectedOnLowerFloor() {
        tracker.resume(setOf("gift_1"), minFloor = 6)
        val u = see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_x")
        assertTrue(u.resumeRejected)
        assertFalse(tracker.runOpen)
        assertTrue(tracker.state.acquiredGiftIds.isEmpty())
        assertEquals(3, tracker.state.currentFloor)   // 지도는 그대로 따라간다
    }

    @Test fun resumeRejectedWhenNewRunStarts() {
        tracker.resume(setOf("gift_1"), minFloor = 6)
        val u = startRun()
        assertTrue(u.resumeRejected)
        assertTrue(u.runStarted)   // 같은 화면에서 새 판을 연다
        assertTrue(tracker.state.acquiredGiftIds.isEmpty())
    }

    @Test fun resumeConfirmsInShopWithLastFloorAndPack() {
        // 게임이 상점에서 바로 다시 열린 경우(제보 13:11). 지도를 기다리면 상점 내내 '?층 팩없음' 이었다.
        tracker.resume(setOf("gift_1"), minFloor = 6, lastPackId = "pack_x")
        val u = see(ScreenKind.SHOP_OR_REST)
        assertTrue(u.resumeConfirmed)
        assertEquals(6, tracker.state.currentFloor)
        assertEquals("pack_x", tracker.state.currentPackId)
        // 다음 지도에서 실제 층으로 고친다
        see(ScreenKind.DUNGEON_MAP, floor = 7, pack = "pack_y")
        assertEquals(7, tracker.state.currentFloor)
        assertEquals("pack_y", tracker.state.currentPackId)
    }

    @Test fun ownedListNeedsTwoFramesInARow() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "pack_x")
        // 창이 열리는 순간 한 장만 엉뚱한 기프트와 맞은 경우(제보 15:22 '사원증')
        assertTrue(see(ScreenKind.OWNED_LIST, gifts = listOf("gift_wrong")).newGiftIds.isEmpty())
        assertTrue(see(ScreenKind.OWNED_LIST, gifts = listOf("gift_real")).newGiftIds.isEmpty())
        assertEquals(listOf("gift_real"), see(ScreenKind.OWNED_LIST, gifts = listOf("gift_real")).newGiftIds.toList())
        assertFalse("gift_wrong" in tracker.state.acquiredGiftIds)
        // 다른 화면을 거치면 처음부터 센다
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_b"))
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "pack_x")
        assertTrue(see(ScreenKind.OWNED_LIST, gifts = listOf("gift_b")).newGiftIds.isEmpty())
    }

    @Test fun asksForQuickSecondLookOnlyWhileUnconfirmed() {
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_x")
        assertFalse(tracker.awaitingSecondLook)
        // 보유 목록에서 처음 본 기프트: 2초를 쉬지 말고 곧 다시 본다
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_1"))
        assertTrue(tracker.awaitingSecondLook)
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_1"))
        assertFalse(tracker.awaitingSecondLook)
        // 이미 받은 것만 보이면 쉰다(보유 목록을 오래 열어 둬도 계속 읽지 않는다)
        see(ScreenKind.OWNED_LIST, gifts = listOf("gift_1"))
        assertFalse(tracker.awaitingSecondLook)
        // 비슷하게만 읽은 획득 팝업도 마찬가지. 똑같이 읽었으면 바로 받으니 기다릴 것이 없다
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_2"))
        assertTrue(tracker.awaitingSecondLook)
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "pack_x")
        assertFalse(tracker.awaitingSecondLook)
        tracker.apply(ScreenKind.GIFT_ACQUIRE, listOf("gift_3"), null, null, plan, exactAcquired = listOf("gift_3"))
        assertFalse(tracker.awaitingSecondLook)
        assertTrue("gift_3" in tracker.state.acquiredGiftIds)
    }

    @Test fun removeGiftUnchecks() {
        startRun()
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        see(ScreenKind.GIFT_ACQUIRE, gifts = listOf("gift_1"))
        assertTrue("gift_1" in tracker.state.acquiredGiftIds)
        tracker.removeGift("gift_1")
        assertFalse("gift_1" in tracker.state.acquiredGiftIds)
    }

    @Test fun resumeConfirmsOnLaterPackSelect() {
        tracker.resume(setOf("gift_1"), minFloor = 6, lastPackId = "pack_x")
        val u = see(ScreenKind.PACK_SELECT, floor = 7)
        assertTrue(u.resumeConfirmed)
        assertEquals(6, tracker.state.currentFloor)
    }

    @Test fun mapFloorJumpIsIgnoredAndCorrected() {
        // 제보 12/21: 3층 지도 머리를 '13층' 으로 읽어 2층에서 13층으로 뛰었다
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "p1")
        see(ScreenKind.PACK_SELECT, floor = 2)
        see(ScreenKind.DUNGEON_MAP, floor = 2, pack = "p2")
        see(ScreenKind.PACK_SELECT, floor = 3)
        see(ScreenKind.DUNGEON_MAP, floor = 13, pack = "p3")
        assertEquals(2, tracker.state.currentFloor)
        see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "p3")
        assertEquals(3, tracker.state.currentFloor)
    }

    @Test fun repeatedJumpIsAccepted() {
        // 앱을 판 중간에 켠 경우처럼 정말로 여러 층을 건너뛴 것은 3장 연속이면 받는다
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "p1")
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "p6")
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "p6")
        assertEquals(1, tracker.state.currentFloor)
        see(ScreenKind.DUNGEON_MAP, floor = 6, pack = "p6")
        assertEquals(6, tracker.state.currentFloor)
    }

    @Test fun stuckHighFloorHealsToChosenFloor() {
        // 이미 높은 층에 잘못 올라가 있어도, 방금 고른 선택 층이 지도에 두 번 나오면 내려온다
        startRun()
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "p1")
        repeat(3) { see(ScreenKind.DUNGEON_MAP, floor = 13, pack = "p1") }
        assertEquals(13, tracker.state.currentFloor)
        see(ScreenKind.PACK_SELECT, floor = 3)
        assertEquals(null, see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "p3").floorCorrectedFrom)
        val u = see(ScreenKind.DUNGEON_MAP, floor = 3, pack = "p3")
        assertEquals(13, u.floorCorrectedFrom)
        assertEquals(3, tracker.state.currentFloor)
    }

    @Test fun eventGiftNeedsTwoReadsOrExact() {
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 1)
        see(ScreenKind.DUNGEON_MAP, floor = 1, pack = "pack_a")
        assertTrue(see(ScreenKind.EVENT_SCENE, gifts = listOf("gift_e")).newGiftIds.isEmpty())
        see(ScreenKind.EVENT_SCENE)   // 글이 흘러나오는 중(후보 없음)이어도 같은 화면이면 표는 남는다
        assertEquals(listOf("gift_e"), see(ScreenKind.EVENT_SCENE, gifts = listOf("gift_e")).newGiftIds.toList())
        // 화면이 바뀌면 한 번 읽기는 버린다
        see(ScreenKind.EVENT_SCENE, gifts = listOf("gift_f"))
        see(ScreenKind.DUNGEON_MAP, floor = 1)
        assertTrue(see(ScreenKind.EVENT_SCENE, gifts = listOf("gift_f")).newGiftIds.isEmpty())
        assertFalse("gift_f" in tracker.state.acquiredGiftIds)
    }

    @Test fun packStaysPutWithinFloor() {
        // 제보 12/22: 9층 BokGak 팩이 움직이는 지도에서 원본 팩으로 가끔 읽혀 오버레이가 오갔다
        startRun()
        see(ScreenKind.PACK_SELECT, floor = 9)
        see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp_bokgak")
        assertFalse(see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp").floorOrPackChanged)
        see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp_bokgak")
        assertFalse(see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp").floorOrPackChanged)
        assertEquals("warp_bokgak", tracker.state.currentPackId)
        // 정말 다른 팩이면 3장 연속으로 바꾼다
        see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp")
        see(ScreenKind.DUNGEON_MAP, floor = 9, pack = "warp")
        assertEquals("warp", tracker.state.currentPackId)
        // 새 층의 첫 팩은 바로 받는다
        see(ScreenKind.PACK_SELECT, floor = 10)
        see(ScreenKind.DUNGEON_MAP, floor = 10, pack = "next")
        assertEquals("next", tracker.state.currentPackId)
    }
}
