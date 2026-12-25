package com.limbus.giftoverlay.service

import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.RunState
import com.limbus.giftoverlay.ocr.ScreenAnalyzer.ScreenKind

/**
 * 한 판의 상태 판단. 화면 판정을 받아 층·팩·보유 기프트·오버레이를 띄울지·난이도를 정한다.
 *
 * 캡처, 오버레이 그리기, 기록 저장, 알림은 서비스가 한다. 여기는 안드로이드에 기대지
 * 않아 화면 판정 순서를 넣어 보는 단위 테스트(RunTrackerTest)로 검사한다.
 */
class RunTracker(
    /** (팩, 층) 조합이 노말·하드 중 한쪽에서만 나오면 그쪽을 돌려준다. */
    private val difficultyHint: (packId: String, floor: Int) -> Difficulty
) {
    companion object {
        /** 판정 불가 화면이 이만큼 이어지면 오버레이를 거둔다(전투로 들어간 경우 등). */
        const val UNKNOWN_HIDE_STREAK = 8
        /** 획득 팝업에서 같은 기프트를 이만큼 읽어야 받는다. */
        const val ACQUIRE_VOTES_NEEDED = 2

        /** 던전 안에서만 나와서, 이어하기를 지도 없이도 확인할 수 있는 화면 */
        private val RESUME_IN_DUNGEON = setOf(
            ScreenKind.SHOP_OR_REST, ScreenKind.REWARD_SELECT, ScreenKind.OWNED_LIST,
            ScreenKind.NODE_ENTER, ScreenKind.GIFT_ACQUIRE
        )
    }

    /** 지금 고른 루트에서 판정에 필요한 것만 */
    data class Plan(
        /** 층 → 그 층에 짜 둔 팩 */
        val floorPacks: Map<Int, String> = emptyMap(),
        /** 루트에 관측 기프트를 정해 뒀는지. 그러면 관측 결과 창은 다시 읽지 않는다. */
        val hasObservedGifts: Boolean = false,
        /** 관측 기프트 중 테마팩 기프트. 판 시작부터 보유로 친다. */
        val observedPackGiftIds: Set<String> = emptySet(),
        /** 루트에 적힌 난이도 */
        val difficulty: Difficulty = Difficulty.UNKNOWN
    )

    data class Update(
        /** 클리어 화면을 봤다. */
        val runCleared: Boolean = false,
        /** 클리어 직전에 층·팩·보유 중 하나라도 있었다. */
        val hadRunData: Boolean = false,
        /** 1층 테마팩 선택에서 새 판을 열었다. */
        val runStarted: Boolean = false,
        /** 클리어 없이 그만둔 판을 닫았다(덱 편성 뒤 시작 관측·1층 팩 선택을 봤다). */
        val runAbandoned: Boolean = false,
        /** 던전 맵에서 층이나 팩이 바뀌었다. */
        val floorOrPackChanged: Boolean = false,
        /** 이번에 처음 받은 기프트 */
        val newGiftIds: List<String> = emptyList(),
        /** newGiftIds 를 먹은 때의 층·팩(같은 프레임에서 층이 바뀌기 전 값) */
        val giftFloor: Int? = null,
        val giftPackId: String? = null,
        /** 테마팩 선택 화면이면 그 층(읽었거나 지금 층 + 1) */
        val packSelectFloor: Int? = null,
        /** 이어하기로 고른 판이 맞다(첫 던전 지도의 층이 그 기록의 마지막 층 이상). */
        val resumeConfirmed: Boolean = false,
        /** 잘못 읽어 올라갔던 층. 지도 층을 바로잡았을 때 그 층 기록을 옮기라고 알린다. */
        val floorCorrectedFrom: Int? = null,
        /** 이어하기로 고른 판이 아니다(더 낮은 층이거나 새 판 시작을 봤다). */
        val resumeRejected: Boolean = false
    ) {
        val stateChanged: Boolean get() = floorOrPackChanged || newGiftIds.isNotEmpty()
    }

    var state = RunState()
        private set
    var overlayAllowed = false
        private set
    var difficulty = Difficulty.UNKNOWN
        private set
    var normalVotes = 0
        private set
    var hardVotes = 0
        private set

    /** 판을 열고 아직 클리어·초기화 전인지. 1층 팩 선택이 매 프레임 잡혀도 한 번만 연다. */
    var runOpen = false
        private set

    /**
     * 판이 열린 채 덱 편성 화면을 봤다. 덱 편성은 던전 밖에서만 나오므로 앞 판을 그만뒀다는
     * 첫 신호다. 시작 관측이나 '1층 테마팩 선택' 을 이어서 보면 앞 판을 닫는다. 신호 하나만
     * 잘못 읽어서는 판이 닫히지 않게 둘을 함께 본다. 던전 맵을 보면 거둔다.
     */
    var pendingNewRun = false
        private set

    /**
     * 이어하기를 골랐을 때 그 기록의 마지막 층. 첫 던전 지도에서 이 층 이상을 읽으면
     * 그 판이 맞다고 보고, 더 낮거나 새 판 시작(시작 관측·1층 팩 선택)을 보면 버린다.
     */
    var resumeMinFloor: Int? = null
        private set

    /**
     * 바로 앞 보유 목록 프레임에서 찾은 기프트. 보유 목록은 아이콘 그림으로 맞추므로
     * 한 장만 맞은 것은 받지 않고, 연달아 두 장에서 같은 것이 나와야 보유로 넣는다.
     */
    private var ownedPrevIds: Set<String> = emptySet()

    /**
     * 이벤트 보상 카드·이야기 글, 시작 관측 화면에서 글자로 맞춘 기프트의 표. 같은 화면이
     * 이어지는 동안 두 번 나와야 받는다(이름이 정확히 같으면 바로). 화면이 바뀌면 지운다.
     */
    private val textVotes = HashMap<String, Int>()
    private var textVotesScreen: ScreenKind? = null

    /** 지금 층에서 지도로 팩을 읽어 정한 층. 같은 층 안에서는 팩을 쉽게 바꾸지 않는다. */
    private var packReadFloor: Int? = null
    private var oddPackId: String? = null
    private var oddPackStreak = 0

    /** 마지막으로 읽은 테마팩 선택 화면의 층. 다음 지도는 이 층이어야 한다. */
    private var lastPackSelectFloor: Int? = null

    /** 지금 층에서 바로 이어지지 않는 지도 층 읽기와 그 연속 횟수 */
    private var oddFloor: Int? = null
    private var oddFloorStreak = 0

    /** 이어하기 기록의 마지막 층 팩. 지도 대신 상점 등에서 이어짐을 확인할 때 잠정 팩으로 쓴다. */
    private var resumePackId: String? = null

    private var unknownStreak = 0
    private val acquireVotes = LinkedHashMap<String, Int>()
    private var acquireCommitted = false

    /**
     * 처음 본 기프트가 두 번째 확인을 기다리는 중인지. 화면이 멈춰 있으면 다음 판정이 2초
     * 뒤라, 서비스가 이걸 보고 곧바로 한 번 더 본다. 두 번 보고도 안 받은 것은 세지 않는다.
     */
    var awaitingSecondLook = false
        private set

    val hasEnteredFloor: Boolean get() = state.currentFloor != null || state.currentPackId != null
    val inDungeon: Boolean get() = hasEnteredFloor || state.acquiredGiftIds.isNotEmpty()

    /** 새 판 대기(알림의 '새 판' 버튼). 판 상태를 모두 비운다. */
    fun reset() {
        clearRun()
        runOpen = false
    }

    /** 캡처 대상 앱이 화면에서 사라졌다. 다시 확실한 화면을 볼 때까지 거둔다. */
    fun hideOverlay() {
        overlayAllowed = false
        unknownStreak = 0
    }

    /** 데이터를 다시 읽었다. 팩 번호·층 정보가 바뀌었을 수 있어 추정만 다시 한다. */
    fun onDataReloaded() {
        acquireVotes.clear()
        acquireCommitted = false
        clearDifficulty()
    }

    /**
     * 기록에서 판을 이어 간다. 보유 기프트는 기록에 남은 것으로 채우고 판은 열어 둔다.
     * 층·팩은 비워 두고 첫 던전 지도에서 읽는다([resumeMinFloor] 로 맞는 판인지 본다).
     */
    fun resume(acquired: Set<String>, minFloor: Int, lastPackId: String? = null) {
        clearRun()
        state = RunState(acquiredGiftIds = acquired)
        runOpen = true
        resumeMinFloor = minFloor
        resumePackId = lastPackId
    }

    /**
     * 지도에서 읽은 층을 받을지. 층은 한 칸씩만 오르므로 지금 층, 다음 층, 방금 고른
     * 테마팩 선택 층은 바로 받는다. 그 밖(두 칸 이상 뛰거나 내려감)은 오독일 수 있어 같은
     * 값이 연달아 나와야 받는다: 올라가는 것은 3장, 내려가는 것은 방금 고른 선택 층과
     * 같을 때만 2장. 제보(12/21): 3층 지도 머리를 '4따13 층람사 중' 으로 읽어 2층에서
     * 13층으로 뛰었고, 뒤로 가는 읽기는 다 버려 판 끝까지 13층에 묶였다.
     */
    private fun acceptMapFloor(f: Int?): Int? {
        if (f == null) return null
        val cur = state.currentFloor
        val expected = f == cur || (cur != null && f == cur + 1) || f == lastPackSelectFloor ||
            (cur == null && lastPackSelectFloor == null)
        val ok = if (expected && (cur == null || f >= cur)) {
            true
        } else {
            oddFloorStreak = if (oddFloor == f) oddFloorStreak + 1 else 1
            oddFloor = f
            when {
                cur != null && f < cur -> f == lastPackSelectFloor && oddFloorStreak >= 2
                else -> oddFloorStreak >= 3
            }
        }
        if (ok) { oddFloor = null; oddFloorStreak = 0 }
        return f.takeIf { ok }
    }

    /**
     * 지도에서 읽은 팩을 받을지. 그 층에서 처음 읽은 팩은 바로 받는다. 한 번 정한 뒤 같은
     * 층에서 다른 팩으로 읽히면 3장 연속이어야 바꾼다. 제보(12/22 9층): 움직이는 지도에서
     * '워프특급 살인사건 BokGak' 의 'BokGak' 이 잘려 원본 팩으로 읽혀, 원본과 BokGak 이
     * 오가며 오버레이 기프트 목록이 계속 바뀌었다. 층 안에서 팩이 바뀌는 일은 없다.
     */
    private fun stickyPack(read: String?, floor: Int?): String? {
        if (read == null) return null
        val cur = state.currentPackId
        if (packReadFloor == null || packReadFloor != floor || cur == null || read == cur) {
            packReadFloor = floor
            oddPackId = null
            oddPackStreak = 0
            return read
        }
        oddPackStreak = if (oddPackId == read) oddPackStreak + 1 else 1
        oddPackId = read
        if (oddPackStreak >= 3) { oddPackId = null; oddPackStreak = 0; return read }
        return cur
    }

    /** 사용자가 기록에서 뺀 기프트를 보유에서도 뺀다. */
    fun removeGift(id: String) {
        if (id in state.acquiredGiftIds) state = state.copy(acquiredGiftIds = state.acquiredGiftIds - id)
    }

    private fun clearRun() {
        ownedPrevIds = emptySet()
        packReadFloor = null
        oddPackId = null
        oddPackStreak = 0
        textVotes.clear()
        textVotesScreen = null
        lastPackSelectFloor = null
        oddFloor = null
        oddFloorStreak = 0
        resumeMinFloor = null
        resumePackId = null
        state = RunState()
        pendingNewRun = false
        overlayAllowed = false
        unknownStreak = 0
        acquireVotes.clear()
        acquireCommitted = false
        clearDifficulty()
    }

    private fun clearDifficulty() {
        difficulty = Difficulty.UNKNOWN
        normalVotes = 0
        hardVotes = 0
    }

    fun apply(
        screen: ScreenKind,
        newlyAcquired: Collection<String>,
        detectedFloor: Int?,
        detectedPackId: String?,
        plan: Plan,
        /** newlyAcquired 중 이름판 글자가 이름과 그대로 같은 것. 한 번만 읽어도 받는다. */
        exactAcquired: Collection<String> = emptyList()
    ): Update {
        awaitingSecondLook = false
        if (screen == ScreenKind.RUN_CLEAR) {
            val hadData = inDungeon
            clearRun()
            runOpen = false
            return Update(runCleared = true, hadRunData = hadData)
        }

        // 이어하기로 고른 판이 맞는지 본다. 새 판 시작을 보면 버리고 아래에서 새 판을 연다.
        var resumeConfirmed = false
        var resumeRejected = false
        resumeMinFloor?.let { min ->
            val newRunSign = screen == ScreenKind.START_OBSERVE ||
                (screen == ScreenKind.PACK_SELECT && detectedFloor == 1)
            if (newRunSign || (screen == ScreenKind.DUNGEON_MAP && detectedFloor != null && detectedFloor < min)) {
                clearRun()
                runOpen = false
                resumeRejected = true
            } else if (screen == ScreenKind.DUNGEON_MAP && detectedFloor != null) {
                resumeMinFloor = null
                resumePackId = null
                resumeConfirmed = true
            } else if (screen == ScreenKind.PACK_SELECT && detectedFloor != null && detectedFloor > 1) {
                // 층과 층 사이 테마팩 선택에서 다시 열린 경우. 다음 층 선택이므로 기록의 마지막
                // 층 이상이면 고른 판이 이어지는 중이다(1층은 위에서 새 판으로 걸렀다).
                if (detectedFloor >= min) {
                    state = state.copy(currentFloor = min, currentPackId = resumePackId)
                    resumeMinFloor = null
                    resumePackId = null
                    resumeConfirmed = true
                } else {
                    clearRun()
                    runOpen = false
                    resumeRejected = true
                }
            } else if (screen in RESUME_IN_DUNGEON) {
                // 게임은 끊긴 자리(상점·보상 선택 등)에서 바로 다시 열린다. 이 화면들은 던전
                // 안에서만 나오므로 고른 판이 이어지는 중이다. 층은 못 읽으니 기록의 마지막
                // 층·팩을 잠정값으로 두고, 다음 지도에서 읽은 층으로 고친다.
                state = state.copy(currentFloor = min, currentPackId = resumePackId)
                resumeMinFloor = null
                resumePackId = null
                resumeConfirmed = true
            }
        }

        // 클리어 화면 없이 그만두고 새 판을 시작한 경우. 예전에는 '새 판' 버튼을 누르지
        // 않으면 앞 판의 보유 기프트와 기록이 새 판으로 이어졌다.
        if (screen == ScreenKind.DECK_SELECT && runOpen && inDungeon) pendingNewRun = true
        var abandoned = false
        if (pendingNewRun && (screen == ScreenKind.START_OBSERVE ||
                (screen == ScreenKind.PACK_SELECT && detectedFloor == 1))
        ) {
            clearRun()
            runOpen = false
            abandoned = true
        }
        if (screen == ScreenKind.DUNGEON_MAP) pendingNewRun = false

        // 획득 팝업에서 나온 후보는 바로 받지 않고 표를 센다. 보유 목록
        // 동기화처럼 다른 화면에서 온 것은 바로 받는다.
        var accepted: Collection<String> = newlyAcquired
        // 루트에 관측 기프트를 정해 뒀으면 판 시작에 이미 보유로 넣었다.
        // 관측 결과 창을 다시 읽으면 오독만 더해지므로 버린다.
        if (screen == ScreenKind.START_OBSERVE && plan.hasObservedGifts) accepted = emptyList()
        // 이벤트·시작 관측: 글자로 비슷하게 맞춘 한 번 읽기는 받지 않는다. 같은 화면에서 두 번
        // 나오거나 이름이 정확히 같아야 받는다(보유 목록·획득 팝업과 같은 기준).
        if (screen == ScreenKind.EVENT_SCENE || screen == ScreenKind.START_OBSERVE) {
            if (textVotesScreen != screen) { textVotes.clear(); textVotesScreen = screen }
            accepted = accepted.filter { id ->
                val v = (textVotes[id] ?: 0) + 1
                textVotes[id] = v
                v >= ACQUIRE_VOTES_NEEDED || id in exactAcquired
            }
        } else if (textVotesScreen != null) {
            textVotes.clear()
            textVotesScreen = null
        }
        // 보유 목록: 두 장 연속으로 나온 것만 받는다. 한 장짜리 오대조(창이 열리거나 목록이
        // 움직이는 순간)는 다음 장에서 사라진다. 늦어지는 것은 한 장(0.3초 안팎)이다.
        if (screen == ScreenKind.OWNED_LIST) {
            val now = newlyAcquired.toSet()
            accepted = now.filter { it in ownedPrevIds }
            ownedPrevIds = now
        } else {
            ownedPrevIds = emptySet()
        }
        if (screen == ScreenKind.GIFT_ACQUIRE) {
            accepted = emptyList()
            for (id in newlyAcquired) {
                val votes = (acquireVotes[id] ?: 0) + 1
                acquireVotes[id] = votes
                // 글자가 이름과 그대로 같으면 두 번째 읽기를 기다리지 않는다. 기다리면
                // 한 바퀴(0.3~1초)가 통째로 늦고, 확인을 빨리 누르면 팝업이 닫힐 때에야 받았다.
                if (votes >= ACQUIRE_VOTES_NEEDED || id in exactAcquired) {
                    accepted = accepted + id
                    acquireCommitted = true
                }
            }
        } else if (acquireVotes.isNotEmpty()) {
            // 팝업이 닫혔다. 예전에는 두 번 못 본 채 끝나면 가장 표가 많은 하나를 받았다.
            // 그런데 그 하나는 이름과 정확히 같지 않은(비슷하게만 맞은) 한 번 읽기라 틀린
            // 기프트가 그대로 들어갔다(제보 12/21 21:54: 하늘색 이름판 '평등' 팝업을 한 번
            // '담요' 로 맞추고, 팝업이 닫히자 받았다). 이제 버린다. 놓친 것은 보유 목록이
            // 나중에 채운다. 정확히 맞은 이름은 위에서 이미 바로 받았다.
            acquireVotes.clear()
            acquireCommitted = false
        }

        // 이번에 처음 본 것만 추린다. 보유 목록 동기화는 지금까지 모은 것을 통째로 돌려준다.
        val fresh = accepted.distinct().filterNot { it in state.acquiredGiftIds }
        awaitingSecondLook = newlyAcquired.any { id ->
            id !in accepted && id !in state.acquiredGiftIds &&
                !(screen == ScreenKind.START_OBSERVE && plan.hasObservedGifts)
        }
        val giftFloor = state.currentFloor
        val giftPackId = state.currentPackId
        if (fresh.isNotEmpty()) state = state.copy(acquiredGiftIds = state.acquiredGiftIds + fresh)

        // 오버레이 가시성. 판정 불가(UNKNOWN)는 '맵이 아님'이 아니므로 바로 바꾸지 않는다.
        when (screen) {
            ScreenKind.DUNGEON_MAP, ScreenKind.SHOP_OR_REST, ScreenKind.REWARD_SELECT -> {
                overlayAllowed = true
                unknownStreak = 0
            }
            ScreenKind.PACK_SELECT, ScreenKind.START_OBSERVE,
            ScreenKind.BATTLE_SETUP, ScreenKind.DECK_SELECT -> {
                overlayAllowed = false
                unknownStreak = 0
            }
            // 맵 위에 겹쳐 뜨거나(입장 패널, 획득 팝업, 보유 목록) 앞 화면을 잇는 화면
            // (이벤트·선택지·전투·로딩)은 가시성을 건드리지 않는다. 입장 패널에서 끄면
            // 맵 → 입장 → 상점에서 상점 인식이 한 번 실패할 때 영영 안 돌아왔다.
            ScreenKind.NODE_ENTER, ScreenKind.EVENT_SCENE, ScreenKind.COMBAT, ScreenKind.LOADING,
            ScreenKind.GIFT_ACQUIRE, ScreenKind.GIFT_INFO, ScreenKind.OWNED_LIST -> unknownStreak = 0
            ScreenKind.UNKNOWN -> {
                unknownStreak++
                if (unknownStreak >= UNKNOWN_HIDE_STREAK) overlayAllowed = false
            }
            ScreenKind.RUN_CLEAR -> Unit
        }

        var floorOrPackChanged = false
        var floorCorrectedFrom: Int? = null
        if (screen == ScreenKind.DUNGEON_MAP) {
            val readFloor = acceptMapFloor(detectedFloor)
            if (readFloor != null && state.currentFloor != null && readFloor < state.currentFloor!!) {
                floorCorrectedFrom = state.currentFloor
            }
            val floorChanged = readFloor != null && state.currentFloor != null && readFloor != state.currentFloor
            // 팩을 못 읽은 프레임에서 알던 팩을 지우면 오버레이가 꺼진다. 다만 층이 바뀌었으면
            // 직전 층 팩은 틀린 값이라 버리고, 짜 둔 루트의 그 층 팩을 잠정값으로 쓴다.
            val plannedPackId = (readFloor ?: state.currentFloor)?.let { plan.floorPacks[it] }
            if (floorChanged) { packReadFloor = null; oddPackId = null; oddPackStreak = 0 }
            val nowFloor = readFloor ?: state.currentFloor
            val readPack = stickyPack(detectedPackId, nowFloor)
            val newPackId = readPack
                ?: (if (floorChanged) null else state.currentPackId)
                ?: plannedPackId
            if (newPackId != state.currentPackId || (readFloor != null && readFloor != state.currentFloor)) {
                state = state.copy(currentFloor = readFloor ?: state.currentFloor, currentPackId = newPackId)
                floorOrPackChanged = true
            }
        }

        var runStarted = false
        var packSelectFloor: Int? = null
        if (screen == ScreenKind.PACK_SELECT) {
            if (detectedFloor != null) lastPackSelectFloor = detectedFloor
            packSelectFloor = detectedFloor ?: state.currentFloor?.let { (it + 1).coerceAtMost(15) }
            if (packSelectFloor == 1) {
                state = state.copy(currentFloor = null, currentPackId = null)
                // 1층 테마팩 선택이 한 판의 시작점이다.
                if (!runOpen) {
                    runOpen = true
                    runStarted = true
                    if (plan.observedPackGiftIds.isNotEmpty()) {
                        state = state.copy(acquiredGiftIds = state.acquiredGiftIds + plan.observedPackGiftIds)
                    }
                }
            }
        }

        return Update(
            runStarted = runStarted,
            runAbandoned = abandoned,
            floorOrPackChanged = floorOrPackChanged,
            newGiftIds = fresh,
            giftFloor = giftFloor,
            giftPackId = giftPackId,
            packSelectFloor = packSelectFloor,
            resumeConfirmed = resumeConfirmed,
            floorCorrectedFrom = floorCorrectedFrom,
            resumeRejected = resumeRejected
        )
    }

    /** 지나온 (층, 팩) 으로 난이도를 가린다. 한 번 정하면 판이 끝날 때까지 둔다. */
    fun updateDifficulty(plan: Plan) {
        if (difficulty != Difficulty.UNKNOWN) return
        if (plan.difficulty != Difficulty.UNKNOWN) {
            difficulty = plan.difficulty
            return
        }
        val floor = state.currentFloor ?: return
        // 6 층 위는 하드에만 있다.
        if (floor >= 6) {
            difficulty = Difficulty.HARD
            return
        }
        val packId = state.currentPackId ?: return
        when (difficultyHint(packId, floor)) {
            Difficulty.NORMAL -> normalVotes++
            Difficulty.HARD -> hardVotes++
            Difficulty.UNKNOWN -> return
        }
        // 한쪽이 둘 이상 앞서야 정한다. 팩 한 번 잘못 읽은 것으로는 안 뒤집힌다.
        if (hardVotes - normalVotes >= 2) difficulty = Difficulty.HARD
        else if (normalVotes - hardVotes >= 2) difficulty = Difficulty.NORMAL
    }
}
