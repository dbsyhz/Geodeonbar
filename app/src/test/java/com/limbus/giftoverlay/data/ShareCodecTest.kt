package com.limbus.giftoverlay.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 시험 코드는 GDB3 제안 문서(Python 참조 구현)와 PC판 거던바 sharecode.py 로 만든 것.
 * 번호표는 packs.json 순서(126개).
 */
class ShareCodecTest {

    private val registry = 126

    private val vector1 = "GDB3:Ag3qsIDsoLjsmKgg642xBQAABQARACoAdwDGCA"
    private val vector2 = "GDB3:AAvstpztmIggNey4tQUAId1EmLEBIrEeBTMCI82W_kEDJD3ONXYFJXcCmtNdYA"
    private val vector3 = "GDB3:DhfqsbDrr7jsp5Eg7Lac7ZiIIOujqO2KuA8AEd1EAyI9zjV2CSOUwpukDRSkexAlHSYVixM2q8nN-3PdFhc9FBkoAcozkxw5vUJwvEuwHxqbbyIraSQMISU8NklnOK-MKB29Qisu9wkKTX0PA6pG4UjLRgrDALVAAAAKTVA"
    private val pcGdb2 = "GDB2:DeqwgOyguOyYqCDrjbEABREqd5w"

    private fun body(code: String) = code.substringAfter(':')

    @Test fun crcCheckValues() {
        val s = "123456789".toByteArray()
        assertEquals(0x29B1, ShareCodec.crc16(s))
        assertEquals(0xF4, ShareCodec.crc8(s))
    }

    @Test fun giftKey() {
        assertEquals(0x9C1E, ShareCodec.giftKey("gift_9c1e47b2"))
        assertNull(ShareCodec.giftKey("pack_9c1e47b2"))
    }

    @Test fun skillCombos() {
        assertEquals(28, ShareCodec.SKILL_COMBOS.size)
        assertEquals(listOf(0, 0, 6), ShareCodec.SKILL_COMBOS[0])
        assertEquals(21, ShareCodec.SKILL_COMBOS.indexOf(listOf(3, 2, 1)) + 1)
    }

    @Test fun vector1PackListOnly() {
        val r = ShareCodec.decodeGdb3(body(vector1), registry)
        assertEquals("가져온 덱", r.name)
        assertEquals(15, r.maxFloor)
        assertEquals(listOf(0, 5, 17, 42, 119), r.packs.map { it.index })
        assertTrue(r.packs.all { it.floor == 0 && it.giftKeys.isEmpty() })
        assertTrue(r.observed.isEmpty())
        assertNull(r.skills)
        assertEquals(vector1, ShareCodec.encodeGdb3(r))
    }

    @Test fun vector2FiveFloors() {
        val r = ShareCodec.decodeGdb3(body(vector2), registry)
        assertEquals("출혈 5층", r.name)
        assertEquals(5, r.maxFloor)
        assertEquals(listOf(0, 1, 2, 3, 5), r.packs.map { it.index })
        assertEquals(listOf(1, 2, 3, 4, 5), r.packs.map { it.floor })
        assertTrue(r.packs.all { it.giftKeys.size == 2 })
        assertEquals(vector2, ShareCodec.encodeGdb3(r))
    }

    @Test fun vector3FullRoute() {
        val r = ShareCodec.decodeGdb3(body(vector3), registry)
        assertEquals("거미집 출혈 루트", r.name)
        assertEquals(15, r.packs.size)
        assertEquals(125, r.packs.last().index)
        assertEquals((1..15).toList(), r.packs.map { it.floor })
        assertEquals(listOf(1, 2, 2, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 0), r.packs.map { it.giftKeys.size })
        assertEquals(listOf(9002, 9313, 9035), r.observed)
        val skills = r.skills!!
        assertEquals(listOf(3, 2, 1), skills[0])
        assertEquals(listOf(2, 2, 2), skills[1])
        assertEquals(listOf(4, 1, 1), skills[2])
        assertNull(skills[3])
        assertEquals(listOf(1, 2, 3), skills[11])
        assertEquals(vector3, ShareCodec.encodeGdb3(r))
        assertTrue(vector3.length < 200)
    }

    @Test fun unknownPackWhenRegistryIsOlder() {
        // 125번 팩이 든 코드를 120개 번호표로 읽으면 '데이터 업데이트' 안내
        expectFailure(ShareCodec.Failure.UNKNOWN_PACK) { ShareCodec.decodeGdb3(body(vector3), 120) }
    }

    @Test fun corruptedWhenOneCharChanges() {
        val b = body(vector2)
        val broken = b.substring(0, 10) + (if (b[10] == 'A') 'B' else 'A') + b.substring(11)
        expectFailure(ShareCodec.Failure.CORRUPTED) { ShareCodec.decodeGdb3(broken, registry) }
        expectFailure(ShareCodec.Failure.CORRUPTED) { ShareCodec.decodeGdb3(b.dropLast(3), registry) }
        expectFailure(ShareCodec.Failure.CORRUPTED) { ShareCodec.decodeGdb3("A!B", registry) }
    }

    @Test fun pcGdb2RoundTrip() {
        val pl = ShareCodec.decodeCompact(body(pcGdb2), registry, legacyCrc = false)
        assertEquals("가져온 덱", pl.name)
        assertEquals(listOf(0, 5, 17, 42, 119), pl.indices)
        assertEquals(pcGdb2, ShareCodec.encodeGdb2(pl.name, pl.indices))
    }

    @Test fun legacyGdsCrc32IsAcceptedOnlyForGds() {
        val main = byteArrayOf(0, 3, 7)
        val crc32Low = (java.util.zip.CRC32().apply { update(main) }.value and 0xFF).toByte()
        val code = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(main + crc32Low)
        assertEquals(listOf(3, 7), ShareCodec.decodeCompact(code, registry, legacyCrc = true).indices)
        expectFailure(ShareCodec.Failure.CORRUPTED) { ShareCodec.decodeCompact(code, registry, legacyCrc = false) }
    }

    @Test fun longNameIsCutOnCharacterBoundary() {
        val r = ShareCodec.Route("가".repeat(40), 15, listOf(ShareCodec.Pack(0, 1, emptyList())))
        val back = ShareCodec.decodeGdb3(body(ShareCodec.encodeGdb3(r)), registry)
        assertEquals("가".repeat(30), back.name)
    }

    private fun expectFailure(kind: ShareCodec.Failure, block: () -> Unit) {
        try {
            block()
            fail("expected $kind")
        } catch (e: ShareCodec.CodecException) {
            assertEquals(kind, e.failure)
        }
    }
}
