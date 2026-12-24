package com.limbus.giftoverlay.data

import com.google.gson.Gson
import com.limbus.giftoverlay.model.PackConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 실제 packs.json 으로 인식 성적표에 나온 오독을 다시 맞춰 본다. */
class NameMatcherTest {

    private val packs = Gson().fromJson(
        File("src/main/assets/LimbusOverlay/packs.json").readText(),
        PackConfig::class.java
    ).packs

    private fun packName(id: String?) = packs.firstOrNull { it.packId == id }?.packName

    @Test fun giftNameSplitOverTwoLines() {
        // 합성 결과 이름판: '시퀀스' 가 '시권스' 로 읽히고 두 줄로 나뉜다
        val g = NameMatcher.matchGift(packs, "강제 얽힘 시권스\n장치")
        assertEquals("강제 얽힘 시퀀스 장치", g?.name)
    }

    @Test fun exactGiftName() {
        assertEquals("빛바랜 시계 케이스", NameMatcher.matchGift(packs, "빛바랜 시계 케이스")?.name)
    }

    @Test fun mapHudPackWithOneWrongChar() {
        val p = NameMatcher.matchPack(packs, "층람사 중\n경험기렇\n딱42", floor = null)
        assertEquals("경험기억", p?.packName)
    }

    @Test fun mapHudPackWithFloorPrefix() {
        val p = NameMatcher.matchPack(packs, "2층 탐사 중\n헬스치킨", floor = 2)
        assertEquals("헬스치킨", p?.packName)
    }

    @Test fun bokgakPackNameIsNotConfusedWithOriginal() {
        val p = NameMatcher.matchPack(packs, "7층 탐사 중\n시간살인시간 BokGak", floor = 7)
        assertEquals("시간살인시간 BokGak", p?.packName)
    }

    @Test fun spiderHousePacksAreNotMixedUp() {
        fun read(t: String) = NameMatcher.matchPack(packs, t, floor = 14)?.packName
        for (finger in listOf("엄지", "검지", "중지", "약지")) {
            assertEquals("거미집 : $finger", read("14층 탐사 중\n거미집 : $finger"))
        }
        // 합성 화면에서 실제로 읽힌 글자
        assertEquals("거미집 : 검지", read("꺼미집검자"))
        assertEquals("거미집 : 약지", read("꺼미집약자"))
        // 한 글자가 틀리면 자모가 가까운 쪽
        assertEquals("거미집 : 엄지", read("거미집업지"))
        assertEquals("거미집 : 중지", read("거미집종지"))
        // 넷 모두와 똑같이 멀면 고르지 않는다(예전에는 늘 엄지였다)
        assertNull(read("거미집:의지"))
        assertNull(read("거미집지"))
    }

    @Test fun hiddenPackIsRecognizedButOnlyWhenReadExactly() {
        val withHidden = Gson().fromJson(
            """{"packs":[{"pack_id":"pack_h","pack_name":"뽕.황","aliases":[],"gifts":[],"floors":[3,4,5,6,7,8,9,10],"hidden":true}]}""",
            PackConfig::class.java
        ).packs.let { packs.filter { p -> p.packName != "뽕.황" } + it }
        val hidden = withHidden.last()
        assertTrue(hidden.hidden)
        assertEquals("뽕.황", NameMatcher.matchPack(withHidden, "3층 탐사 중\n뽕.황", floor = 3)?.packName)
        assertEquals("뽕.황", NameMatcher.matchPack(withHidden, "8층 탐사 중\n뽕 황", floor = 8)?.packName)
        // 두 글자 잡음을 비슷하다고 받지 않는다
        for (noise in listOf("상황", "당황", "황금", "뽕나", "공황")) {
            assertTrue(noise, NameMatcher.matchPack(withHidden, "3층 탐사 중\n$noise", floor = 3)?.packName != "뽕.황")
        }
        // 히든 표시가 없는 팩은 false 로 읽힌다(예전 packs.json 도 마찬가지)
        assertTrue(packs.filter { it.packName != "뽕.황" }.none { it.hidden })
    }

    @Test fun nonsenseMatchesNothing() {
        assertNull(NameMatcher.matchGift(packs, "가나다라마바사아자차카타파하"))
        assertNull(NameMatcher.matchGift(packs, "a"))
    }

    @Test fun floorPoolNarrowsCandidates() {
        val pool = NameMatcher.giftPoolForFloor(packs, 1)
        assertNotNull(pool)
        assertTrue(pool!!.size < packs.size)
        assertTrue(pool.all { it.floors.isEmpty() || 1 in it.floors })
    }

    @Test fun ownedListFallsBackToExactNameAcrossPacks() {
        // 1층 후보 밖 기프트라도 글자가 그대로 같으면 받는다
        val g = NameMatcher.matchGiftFromOwnedList(packs, "강제 얽힘 시퀀스 장치", null, 1)
        assertEquals("강제 얽힘 시퀀스 장치", g?.name)
    }

    @Test fun difficultyHintFromFloors() {
        for (p in packs) {
            for (f in 1..15) {
                val hint = PackRules.difficultyHint(p, f)
                if (hint == com.limbus.giftoverlay.model.Difficulty.NORMAL) assertTrue(f in p.floorsNormal)
                if (hint == com.limbus.giftoverlay.model.Difficulty.HARD) assertTrue(f in p.floorsHard)
            }
        }
        assertNull(packName("none"))
    }

    @Test fun twoCharNamesNeedExactRead() {
        // 두 글자 이름은 한 글자 틀린 읽기로 맞추지 않는다('평등' 오독이 '담요' 로)
        assertNull(NameMatcher.matchGift(packs, "담오"))
        assertEquals("담요", NameMatcher.matchGift(packs, "담요")?.name)
    }

    @Test fun shortFragmentDoesNotMatchLongName() {
        assertNull(NameMatcher.matchGift(packs, "강제 얽힘"))
        assertEquals(0, NameMatcher.fuzzyAllowance("담요"))
        assertTrue(NameMatcher.longEnough("힐향도래", "혈향도래"))
    }

    @Test fun nearMissesFromReportStillMatch() {
        // 인식 성적표에서 비슷한 이름으로 바르게 고친 읽기들
        assertEquals("슬픈 봉제인형", NameMatcher.matchGift(packs, "슬플 봉제인형")?.name)
        assertEquals("탱고 닭양념장", NameMatcher.matchGift(packs, "랭고 닭양념장")?.name)
    }

    @Test fun linePackDigitsMustMatch() {
        // 제보 12/22: 6호선 카드를 5호선으로 맞춰 테두리·이름을 붙였다
        assertEquals("6호선 - 염오", NameMatcher.matchPack(packs, "6호선\n염오", floor = 13)?.packName)
        assertEquals("6호선 - 회상", NameMatcher.matchPack(packs, "6호선 - 회상", floor = 13)?.packName)
        assertTrue(NameMatcher.matchPack(packs, "6호선", floor = 13)?.packName != "5호선")
        assertNull(NameMatcher.matchPack(packs, "호선", floor = 13))
        assertEquals("5호선", NameMatcher.matchPack(packs, "5호선", floor = 13)?.packName)
    }

    @Test fun linePackSubtitleBeatsMisreadDigit() {
        // 성적표 103·155·157·158·159 의 실제 카드 글자
        val reads = mapOf(
            "|6호선4회상'" to "6호선 - 회상", "5호선입오" to "6호선 - 염오",
            "|5호선염오" to "6호선 - 염오", "'5호선 회상r" to "6호선 - 회상",
            "'G호선염오" to "6호선 - 염오", "'5호센회성/" to "6호선 - 회상",
            "'6호선애종" to "6호선 - 애증", "5호선애종" to "6호선 - 애증",
            "|2호선종착역" to "2호선 - 종착역", "4호선- 제3 구간" to "4호선 - 제 3 구간",
            "3호선" to "3호선"
        )
        for ((read, want) in reads) {
            assertEquals(read, want, NameMatcher.matchPack(packs, read, floor = 13)?.packName)
        }
    }

    @Test fun trailingJunkStillMatchesPack() {
        // 성적표 161: '넘쳐흐른 탐식' 카드를 이렇게 읽었다
        assertEquals("넘쳐흐른 탐식", NameMatcher.matchPack(packs, "넘처흐른람식력", floor = 10)?.packName)
        assertEquals("1호선 : 광기", NameMatcher.matchPack(packs, "어호선\"광커!", floor = 11)?.packName)
    }

    @Test fun prefixFallbackNeedsUniquePrefix() {
        assertEquals("블랙 컨슈머", NameMatcher.matchPackByPrefix(packs, "|블랙'련머시", 11)?.packName)
        assertEquals("블랙 컨슈머", NameMatcher.matchPackByPrefix(packs, "블랙련로시", 11)?.packName)
        assertNull(NameMatcher.matchPackByPrefix(packs, "6호선", 11))   // 짧다
        assertNull(NameMatcher.matchPackByPrefix(packs, "블랙", 11))
    }

    @Test fun confusableKeyFoldsRieulTieut() {
        assertEquals(NameMatcher.confusableKey("불 꺼진 랜턴"), NameMatcher.confusableKey("불 꺼진 랜련"))
        assertEquals(NameMatcher.confusableKey("털방울 모자"), NameMatcher.confusableKey("렬방울 모자"))
        assertEquals(NameMatcher.confusableKey("회중시계 : 타입 E"), NameMatcher.confusableKey("회중시계:라입E"))
        assertTrue(NameMatcher.confusableKey("평등") != NameMatcher.confusableKey("담요"))
    }

    @Test fun twoLineCardNameJoins() {
        assertEquals("어느 도서관의 어떤 책 속으로",
            NameMatcher.matchPack(packs, "어느 도서관의\n어떤 책 속으로", floor = 15)?.packName)
    }
}
