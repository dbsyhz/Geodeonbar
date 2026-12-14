package com.limbus.giftoverlay.data

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * 숫자로 적는 짧은 공유 코드. 안드로이드 API 에 기대지 않아 JVM 단위 테스트로 검사한다.
 *
 * GDB3 (안드로이드판이 만든다)
 *   "GDB3:" + base64url( 본문 || CRC-16/CCITT-FALSE(본문) 2B big-endian )
 *   본문 = 플래그 1B | 이름 길이 1B | 이름 utf-8 | 팩 개수 1B | 팩 항목... | [관측] | [스킬 8B]
 *   팩 항목 = 팩 번호(LEB128) | 층(하위 4비트, 0=없음)·목표 수(상위 4비트) | 목표 기프트 키 2B × 목표 수
 *   15층 루트가 GDB1(JSON+zlib) 720~980자에서 100~180자로 준다.
 *
 * GDB2 (PC판 거던바가 만든다), GDS (PC판 0.1.35~0.1.39)
 *   "GDB2:" + base64url( 이름 길이 1B | 이름 utf-8 | 팩 번호(LEB128)... | CRC-8 1B )
 *   GDS 는 같은 모양에 CRC32 하위 1바이트를 쓰던 코드도 있어 둘 다 받는다.
 *
 * 팩 번호는 packs.json 의 팩 순서다. PC판 번호표와 앞 120개가 같고, 새 팩은 맨 뒤에만 붙는다.
 */
object ShareCodec {

    enum class Failure { CORRUPTED, UNSUPPORTED_VERSION, UNKNOWN_PACK }

    class CodecException(val failure: Failure) : Exception(failure.name)

    data class Pack(val index: Int, val floor: Int, val giftKeys: List<Int>)

    data class Route(
        val name: String,
        val maxFloor: Int,
        val packs: List<Pack>,
        val observed: List<Int> = emptyList(),
        /** 수감자 순서로 12칸. 칸마다 (1스킬, 2스킬, 3스킬) 개수, 안 정했으면 null */
        val skills: List<List<Int>?>? = null
    )

    data class PackList(val name: String, val indices: List<Int>)

    const val GDB3_PREFIX = "GDB3:"
    const val GDB2_PREFIX = "GDB2:"
    const val MAX_PACKS = 100
    const val MAX_TARGETS = 15
    const val MAX_OBSERVED = 3
    const val SINNER_COUNT = 12

    /** 1·2·3스킬 개수 조합 28가지. 코드에는 위치 + 1 을 적는다(0 은 '정하지 않음'). */
    val SKILL_COMBOS: List<List<Int>> =
        (0..6).flatMap { a -> (0..6 - a).map { b -> listOf(a, b, 6 - a - b) } }

    private val MAX_FLOOR_TO_CODE = mapOf(5 to 0, 10 to 1, 15 to 2)
    private val CODE_TO_MAX_FLOOR = mapOf(0 to 5, 1 to 10, 2 to 15)
    private val B64URL = Regex("^[A-Za-z0-9_-]+$")
    private val GIFT_ID = Regex("^gift_[0-9a-fA-F]{8}$")

    // ------------------------------------------------------------ 공통

    /** CRC-16/CCITT-FALSE: 다항식 0x1021, 초깃값 0xFFFF, 반전 없음. "123456789" → 0x29B1 */
    fun crc16(data: ByteArray, len: Int = data.size): Int {
        var c = 0xFFFF
        for (i in 0 until len) {
            c = c xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                c = if (c and 0x8000 != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF
            }
        }
        return c
    }

    /** PC판 GDB2 의 CRC-8: 다항식 0x07, 초깃값 0. "123456789" → 0xF4 */
    fun crc8(data: ByteArray, len: Int = data.size): Int {
        var c = 0
        for (i in 0 until len) {
            c = c xor (data[i].toInt() and 0xFF)
            repeat(8) {
                c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF
            }
        }
        return c
    }

    /** 'gift_9c1e47b2' → 0x9C1E. 같은 팩 안에서만 구분되면 된다. 형식이 다르면 null. */
    fun giftKey(giftId: String): Int? =
        if (GIFT_ID.matches(giftId)) giftId.substring(5, 9).toInt(16) else null

    private fun putUleb(out: MutableList<Byte>, value: Int) {
        var n = value
        while (true) {
            val b = n and 0x7F
            n = n ushr 7
            out.add((if (n != 0) b or 0x80 else b).toByte())
            if (n == 0) return
        }
    }

    private class Reader(val data: ByteArray, val end: Int) {
        var pos = 0
        fun u8(): Int {
            if (pos >= end) throw CodecException(Failure.CORRUPTED)
            return data[pos++].toInt() and 0xFF
        }
        fun uleb(): Int {
            var n = 0
            var shift = 0
            while (true) {
                if (shift > 21) throw CodecException(Failure.CORRUPTED)
                val b = u8()
                n = n or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return n
                shift += 7
            }
        }
        fun utf8(len: Int): String {
            if (pos + len > end) throw CodecException(Failure.CORRUPTED)
            val s = runCatching {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, pos, len)).toString()
            }.getOrNull() ?: throw CodecException(Failure.CORRUPTED)
            pos += len
            return s
        }
    }

    private fun b64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun unb64(body: String): ByteArray {
        if (!B64URL.matches(body)) throw CodecException(Failure.CORRUPTED)
        return runCatching { Base64.getUrlDecoder().decode(body) }.getOrNull()
            ?: throw CodecException(Failure.CORRUPTED)
    }

    private fun utf8Bytes(name: String, maxBytes: Int): ByteArray {
        var s = name
        var b = s.toByteArray(Charsets.UTF_8)
        while (b.size > maxBytes && s.isNotEmpty()) {
            s = s.dropLast(1)
            b = s.toByteArray(Charsets.UTF_8)
        }
        return b
    }

    // ------------------------------------------------------------ GDB3

    fun encodeGdb3(route: Route): String {
        val packs = route.packs.take(MAX_PACKS)
        val observed = route.observed.take(MAX_OBSERVED)
        val skills = route.skills?.takeIf { s -> s.any { it != null } }
        val body = mutableListOf<Byte>()
        body.add(
            ((MAX_FLOOR_TO_CODE[route.maxFloor] ?: 2) or
                (if (observed.isNotEmpty()) 0x04 else 0) or
                (if (skills != null) 0x08 else 0)).toByte()
        )
        val name = utf8Bytes(route.name, 90)
        body.add(name.size.toByte())
        name.forEach { body.add(it) }
        body.add(packs.size.toByte())
        for (p in packs) {
            putUleb(body, p.index)
            val keys = p.giftKeys.take(MAX_TARGETS)
            body.add(((p.floor.coerceIn(0, 15)) or (keys.size shl 4)).toByte())
            for (k in keys) {
                body.add(((k ushr 8) and 0xFF).toByte())
                body.add((k and 0xFF).toByte())
            }
        }
        if (observed.isNotEmpty()) {
            body.add(observed.size.toByte())
            observed.forEach { putUleb(body, it) }
        }
        if (skills != null) {
            var bits = 0L
            for (i in 0 until SINNER_COUNT) {
                val combo = skills.getOrNull(i)?.let { SKILL_COMBOS.indexOf(it) + 1 } ?: 0
                bits = (bits shl 5) or combo.toLong()
            }
            for (shift in 56 downTo 0 step 8) body.add(((bits ushr shift) and 0xFF).toByte())
        }
        val bytes = body.toByteArray()
        val crc = crc16(bytes)
        return GDB3_PREFIX + b64(bytes + byteArrayOf((crc ushr 8).toByte(), crc.toByte()))
    }

    /** body 는 "GDB3:" 뒤의 글자. registrySize 는 아는 팩 수(packs.json 팩 수). */
    fun decodeGdb3(body: String, registrySize: Int): Route {
        val data = unb64(body)
        if (data.size < 6) throw CodecException(Failure.CORRUPTED)
        val mainLen = data.size - 2
        val crc = ((data[mainLen].toInt() and 0xFF) shl 8) or (data[mainLen + 1].toInt() and 0xFF)
        if (crc16(data, mainLen) != crc) throw CodecException(Failure.CORRUPTED)
        val r = Reader(data, mainLen)
        val flags = r.u8()
        if (flags and 0xF0 != 0 || flags and 0x03 == 3) throw CodecException(Failure.UNSUPPORTED_VERSION)
        val name = r.utf8(r.u8())
        val count = r.u8()
        val packs = ArrayList<Pack>(count)
        repeat(count) {
            val index = r.uleb()
            if (index >= registrySize) throw CodecException(Failure.UNKNOWN_PACK)
            val fb = r.u8()
            val keys = List(fb ushr 4) { (r.u8() shl 8) or r.u8() }
            packs.add(Pack(index, fb and 0x0F, keys))
        }
        val observed = if (flags and 0x04 != 0) List(r.u8()) { r.uleb() } else emptyList()
        var skills: List<List<Int>?>? = null
        if (flags and 0x08 != 0) {
            var bits = 0L
            repeat(8) { bits = (bits shl 8) or r.u8().toLong() }
            skills = (0 until SINNER_COUNT).map { k ->
                val v = ((bits ushr (5 * (SINNER_COUNT - 1 - k))) and 0x1F).toInt()
                SKILL_COMBOS.getOrNull(v - 1)
            }
        }
        if (r.pos != mainLen) throw CodecException(Failure.CORRUPTED)
        return Route(name, CODE_TO_MAX_FLOOR.getValue(flags and 0x03), packs, observed, skills)
    }

    // ------------------------------------------------------------ GDB2 / GDS

    /** PC판 거던바가 읽는 코드. 층·목표는 담지 않는다. */
    fun encodeGdb2(name: String, indices: List<Int>): String {
        val body = mutableListOf<Byte>()
        val nb = utf8Bytes(name, 90)
        body.add(nb.size.toByte())
        nb.forEach { body.add(it) }
        indices.forEach { putUleb(body, it) }
        val bytes = body.toByteArray()
        return GDB2_PREFIX + b64(bytes + crc8(bytes).toByte())
    }

    /**
     * GDB2·GDS 본문을 읽는다. legacyCrc 이면 예전 GDS 의 CRC32 하위 1바이트도 받는다.
     * PC판처럼 팩 번호는 2바이트까지만 받는다.
     */
    fun decodeCompact(body: String, registrySize: Int, legacyCrc: Boolean): PackList {
        val data = unb64(body)
        if (data.size < 3) throw CodecException(Failure.CORRUPTED)
        val mainLen = data.size - 1
        val check = data[mainLen].toInt() and 0xFF
        val crcOk = crc8(data, mainLen) == check || (legacyCrc &&
            (java.util.zip.CRC32().apply { update(data, 0, mainLen) }.value and 0xFF).toInt() == check)
        if (!crcOk) throw CodecException(Failure.CORRUPTED)
        val r = Reader(data, mainLen)
        val name = r.utf8(r.u8())
        val indices = mutableListOf<Int>()
        while (r.pos < mainLen) {
            var n = r.u8()
            if (n and 0x80 != 0) {
                val hi = r.u8()
                if (hi == 0 || hi and 0x80 != 0) throw CodecException(Failure.CORRUPTED)
                n = (n and 0x7F) or (hi shl 7)
            }
            if (n >= registrySize) throw CodecException(Failure.UNKNOWN_PACK)
            indices.add(n)
        }
        return PackList(name, indices)
    }
}
