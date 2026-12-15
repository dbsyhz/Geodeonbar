package com.limbus.giftoverlay.data

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackConfig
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
