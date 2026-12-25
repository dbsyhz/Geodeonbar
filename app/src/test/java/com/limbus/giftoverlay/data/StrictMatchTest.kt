package com.limbus.giftoverlay.data

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackConfig
import com.limbus.giftoverlay.model.PackData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 테마팩 고유가 아닌 기프트까지 기록할 때 쓰는 엄격한 대조. 실제 데이터로 본다. */
class StrictMatchTest {

    private val gson = Gson()
    private val packs = gson.fromJson(
        File("src/main/assets/LimbusOverlay/packs.json").readText(), PackConfig::class.java
    ).packs
    private val names = gson.fromJson(
        File("src/main/assets/LimbusOverlay/gift_names.json").readText(), JsonObject::class.java
    ).getAsJsonObject("names").entrySet().associate { it.key to it.value.asString }

    // PackRepository.allGiftsForNameMatch 와 같은 방식으로 후보를 만든다
    private val all: List<GiftData> = run {
        val packGifts = packs.flatMap { it.gifts }.distinctBy { it.id }
        val byName = packGifts.map { NameMatcher.normalize(it.name) }.toSet()
        packGifts + names.mapNotNull { (id, n) ->
            if (NameMatcher.normalize(n) in byName) null else GiftData("g$id", n, emptyList(), "icons/egogift_$id.png")
        }
    }

    @Test fun commonGiftExact() {
        val (g, exact) = NameMatcher.matchStrict(all, "도착증")!!
        assertEquals("g9002", g.id)
        assertTrue(exact)
    }

    @Test fun packGiftKeepsPackId() {
        // 같은 이름이 테마팩에 있으면 테마팩 id 로 남겨야 보유 표시와 어긋나지 않는다
        val (g, _) = NameMatcher.matchStrict(all, "굴레")!!
        assertTrue(g.id.startsWith("gift_"))
    }

    @Test fun oneCharOffOnLongNameIsAcceptedButNotExact() {
        val (g, exact) = NameMatcher.matchStrict(all, "출혈성 쇼그")!!
        assertEquals("출혈성 쇼크", g.name)
        assertFalse(exact)
    }

    @Test fun hanjaNameIsReadByItsHangulPart() {
        // 12/25 진단에서 실제로 읽힌 글자. 한자는 매번 다르게 읽힌다
        for (read in listOf("본국검보[추원", "본국검보[추u", "본국검보\n[本國劍譜]", "본국검보")) {
            val (g, exact) = NameMatcher.matchStrict(all, read)!!
            assertEquals("본국검보[本國劍譜]", g.name)
            assertTrue(read, exact)
        }
        assertNull(NameMatcher.matchStrict(all, "본국컴보[원"))
        // '탁마' 라는 다른 기프트가 있다
        assertEquals("절차탁마(切磋琢磨)", NameMatcher.matchStrict(all, "절차탁마(1Z웃i")!!.first.name)
        assertEquals("탁마", NameMatcher.matchStrict(all, "탁마")!!.first.name)
        val pool = listOf(PackData("p", "p", gifts = all.filter { it.name.endsWith("탁마") || it.name.startsWith("절차탁마") }))
        assertEquals("절차탁마(切磋琢磨)", NameMatcher.matchGiftIn(pool, "절차탁마(1Z웃i")!!.name)
        assertEquals("탁마", NameMatcher.matchGiftIn(pool, "탁마")!!.name)
    }

    @Test fun noOtherGiftStartsWithAHanjaNamesHangul() {
        // 새 기프트가 이 규칙을 깨면 여기서 걸린다
        val hanja = all.filter { NameMatcher.readsHanjaName(it, NameMatcher.normalize(it.name)) }
        assertEquals(5, hanja.map { it.name }.distinct().size)
        for (h in hanja) for (g in all) {
            if (g.name != h.name) assertFalse("${h.name} / ${g.name}", NameMatcher.readsHanjaName(h, NameMatcher.normalize(g.name)))
        }
    }

    private fun near(name: String, read: String) =
        NameMatcher.isNearExact(all.first { it.name == name }, all, read)

    @Test fun oneJamoOffReadsAreNearExact() {
        // 12/24 진단에서 실제로 읽힌 글자
        assertTrue(near("닳고 닳은 숫돌", "닳고 닮은 숫돌"))
        assertTrue(near("네뷸라이저", "네불라이저"))
        assertTrue(near("감합된 톱니바퀴", "감합된 톰니바퀴"))
        assertTrue(near("흑염 파이프", "흑엽파이프"))
        assertTrue(near("강제 얽힘 시퀀스 장치", "강제 얽힘\n시권스 장치"))
    }

    @Test fun nearExactRefusesRiskyReads() {
        assertFalse(near("평등", "펑등"))                       // 짧은 이름
        assertFalse(near("닳고 닳은 숫돌", "닮고 많은 숫돌"))      // 두 글자 차이
        assertFalse(near("슬픈 봉제인형", "기쁜 봉제인형"))        // 다른 기프트
        assertFalse(near("슬픈 봉제인형", "슬쁜 봉제인형"))        // 닮은 이름이 따로 있다
        assertFalse(near("제 1종 영구기관", "제 5종 영구기관"))    // 숫자만 다른 기프트
    }

    @Test fun nearExactNeverPicksAnotherGift() {
        // 어떤 기프트의 자모를 아무거나 하나 바꿔도 다른 기프트로 확정되지 않는다
        val rnd = java.util.Random(7)
        val norm = all.associateWith { NameMatcher.normalize(it.name) }
        for ((truth, name) in norm) repeat(20) {
            val at = name.indices.filter { name[it].code in 0xAC00..0xD7A3 }
            if (at.isEmpty()) return@repeat
            val i = at[rnd.nextInt(at.size)]
            val v = name[i].code - 0xAC00
            val c = when (rnd.nextInt(3)) {
                0 -> rnd.nextInt(19) * 588 + v % 588
                1 -> v / 588 * 588 + rnd.nextInt(21) * 28 + v % 28
                else -> v / 28 * 28 + rnd.nextInt(28)
            }
            val read = name.replaceRange(i, i + 1, (0xAC00 + c).toChar().toString())
            for ((other, otherName) in norm) {
                if (otherName == name || NameMatcher.levenshtein(otherName, read) > 1) continue
                assertFalse("$name → $read → $otherName", NameMatcher.isNearExact(other, all, read))
            }
        }
    }

    @Test fun shortNamesMustBeExact() {
        // 네 글자 이하는 한 글자만 달라도 다른 기프트일 수 있다
        assertNull(NameMatcher.matchStrict(all, "도착중"))
    }

    @Test fun twoLinePlateIsJoined() {
        val (g, exact) = NameMatcher.matchStrict(all, "생강꽃, 안경 그리고\n전해진 편지")!!
        assertEquals("생강꽃, 안경 그리고 전해진 편지", g.name)
        assertTrue(exact)
    }

    @Test fun garbageMatchesNothing() {
        assertNull(NameMatcher.matchStrict(all, "확인"))
        assertNull(NameMatcher.matchStrict(all, "E.G.O 기프트를 획득했습니다."))
    }
}
