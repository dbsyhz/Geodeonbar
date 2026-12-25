package com.limbus.giftoverlay.data

import com.limbus.giftoverlay.model.Difficulty
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackData
import kotlin.math.min

/**
 * OCR 글자를 팩·기프트 이름에 맞춘다. 팩 목록을 받아 쓰고 안드로이드에 기대지 않아
 * 단위 테스트(NameMatcherTest)로 검사한다.
 */
object NameMatcher {

    /** 이름 비교에서 빼는 글자: 한글·영문·숫자 말고 전부 */
    private val NON_NAME_CHARS = Regex("[^가-힣A-Za-z0-9]")

    /**
     * OCR 문자열에서 테마팩을 찾는다.
     *
     * [floor] 를 주면 그 층에 나올 수 있는 팩만 후보로 본다. 예를 들어 '한 봄 밤의 꿈 2' 는
     * 11~15 층 전용이라 1 층에서는 나올 수 없는데, 층을 안 보고 글자만 맞추다 보니
     * 1 층 기록에 그 팩이 박히는 일이 있었다. 그 층에 가능한 팩이 하나도 없으면 전체에서 찾는다.
     */
    fun matchPack(packs: List<PackData>, ocrText: String, floor: Int? = null): PackData? {
        val pool = if (floor != null) packs.filter { it.floors.isEmpty() || floor in it.floors } else packs
        return matchPackIn(if (pool.isEmpty()) packs else pool, ocrText)
    }

    /**
     * 마지막 수단: 앞 두 글자가 같고 길이가 비슷한 팩이 그 층에 딱 하나면 그 팩.
     * 글꼴이 심하게 꾸며진 카드 이름은 앞 몇 글자만 맞게 읽힌다('블랙 컨슈머' → '블랙련머시',
     * '블랙련로시'). 팩 선택 화면에서 이름을 하나도 못 맞춘 빈 칸에만 쓴다.
     */
    fun matchPackByPrefix(packs: List<PackData>, ocrText: String, floor: Int?): PackData? {
        val pool = if (floor != null) packs.filter { it.floors.isEmpty() || floor in it.floors } else packs
        val reads = ocrText.lines().map { normalize(it).trimStart { c -> c !in '가'..'힣' && !c.isLetterOrDigit() } }
            .filter { it.length >= 4 && it[0] in '가'..'힣' && it[1] in '가'..'힣' }
        for (read in reads) {
            val hits = pool.filter { p ->
                val n = normalize(p.packName)
                n.length >= 4 && n.startsWith(read.substring(0, 2)) && kotlin.math.abs(n.length - read.length) <= 1
            }
            if (hits.size == 1) return hits[0]
        }
        return null
    }

    fun matchPackIn(packs: List<PackData>, ocrText: String): PackData? {
        val cleaned = ocrText.replace(Regex("""\d{1,2}\s*층\s*탐사\s*중?"""), "")
        // 줄을 이어 붙인 글자도 본다. 카드 이름이 두 줄로 갈려 읽히면('6호선' / '염오',
        // '어느 도서관의' / '어떤 책 속으로') 줄마다로는 맞는 팩이 없고, 앞줄만 다른 팩
        // ('5호선')에 비슷하게 걸렸다. 이어 붙이면 '6호선염오' 로 정확히 맞는다.
        val lines = (ocrText.lines() + cleaned.lines() + listOf(cleaned))
            .map { normalize(it) }
            .filter { it.length >= 2 }
            .distinct()
        if (lines.isEmpty()) return null

        // 'N호선' 팩은 숫자보다 부제로 가른다. 카드의 기울어진 '6' 은 '5', 'G', '4' 로
        // 읽히기 일쑤라('5호선염오', 'G호선염오', '5호센회성') 숫자로 맞추면 6호선 카드가
        // 부제 없는 '5호선' 이 됐다. 부제가 읽혔으면 부제가 맞는 호선 팩만 본다.
        val subtitled = lines.filter { lineSuffix(it) != null }
        for (line in subtitled) {
            matchLinePackBySubtitle(packs, line)?.let { return it }
        }

        var bestExactPack: PackData? = null
        var bestExactLen = 0
        val fuzzy = mutableListOf<Triple<PackData, String, String>>()   // 가장 가까운 팩들(팩, 줄, 이름)
        var bestScore = Int.MAX_VALUE

        for (pack in packs) {
            val candidates = (listOf(pack.packName) + pack.aliases).map { normalize(it) }
            for (cand in candidates) {
                if (cand.isEmpty()) continue
                val candDigits = cand.filter { it.isDigit() }
                for (line in lines) {
                    // 부제가 붙은 호선 글자를 부제 없는 호선 팩('5호선')에 맞추지 않는다.
                    if (line in subtitled && cand.contains("호선")) continue
                    // 숫자가 다르면 다른 팩이다('6호선' 은 '5호선' 이 아니다). 숫자 한 글자 차이를
                    // 오독으로 보고 맞추면 6호선 카드마다 5호선 테두리가 붙었다(제보 12/22, 103번).
                    val digitsDiffer = candDigits.isNotEmpty() && line.filter { it.isDigit() } != candDigits
                    if (line.contains(cand) ||
                        (!digitsDiffer && cand.contains(line) && line.length >= cand.length - 1)
                    ) {
                        if (cand.length > bestExactLen) {
                            bestExactLen = cand.length
                            bestExactPack = pack
                        }
                    }
                    if (digitsDiffer) continue
                    // 끝에 딴 글자가 붙어 읽히면('넘처흐른람식력') 통째로 비교해서는 멀다.
                    // 이름 길이만큼 잘라 가장 가까운 자리와도 비교한다.
                    val dist = minOf(levenshtein(line, cand), windowDistance(line, cand))
                    val maxAllowed = when {
                        // 아주 드물게 나오는 팩('뽕.황' 0.02%)이라, 두 글자 잡음을 비슷하다고
                        // 받으면 진짜보다 가짜가 훨씬 많다. 짧은 이름은 그대로 읽어야 한다.
                        pack.hidden && cand.length <= 4 -> 0
                        cand.length <= 4 -> 1
                        else -> 2
                    }
                    if (dist > maxAllowed || dist > bestScore) continue
                    if (dist < bestScore) fuzzy.clear()
                    bestScore = dist
                    fuzzy += Triple(pack, line, cand)
                }
            }
        }
        return bestExactPack ?: closestPack(fuzzy)
    }

    /**
     * 똑같이 비슷한 팩이 여럿이면 자모로 더 가까운 하나. 그래도 같으면 고르지 않는다.
     * '거미집 : 엄지/검지/중지/약지' 는 한 글자만 달라 '거미집의지' 가 넷 모두와 한 글자
     * 차이인데, 목록 순서로 먼저인 엄지를 골라 엉뚱한 팩이 됐다(12/25).
     */
    private fun closestPack(hits: List<Triple<PackData, String, String>>): PackData? {
        val byPack = hits.groupBy { it.first.packId }
        if (byPack.size <= 1) return hits.firstOrNull()?.first
        val scored = byPack.values
            .map { v -> v.first().first to v.minOf { jamoDistance(it.second, it.third) } }
            .sortedBy { it.second }
        return if (scored[0].second < scored[1].second) scored[0].first else null
    }

    /** 초성·중성·종성으로 풀어 잰 거리. 줄이 더 길면 이름 길이만큼 잘라 가장 가까운 자리로 잰다. */
    private fun jamoDistance(line: String, name: String): Int {
        fun split(s: String) = buildString {
            for (c in s) {
                val v = c.code - 0xAC00
                if (v !in 0 until 11172) append(c).append('\u0000').append('\u0000')
                else append('\u1100' + v / 588).append('\u1161' + v % 588 / 28).append('\u11A7' + v % 28)
            }
        }
        val target = split(name)
        val whole = levenshtein(split(line), target)
        return if (line.length <= name.length) whole
        else minOf(whole, line.windowed(name.length).minOf { levenshtein(split(it), target) })
    }

    /**
     * OCR 문자열에서 가장 유사한 에고기프트를 찾는다.
     *
     * [preferPackId] 를 주면 그 팩의 기프트부터 본다. 획득 팝업은 지금 층의 팩에서 나오므로
     * 후보가 200개에서 대여섯 개로 준다. 층을 알면 그 층에 나올 수 있는 팩의 기프트만 본다.
     * 층을 아는데도 거기서 못 나오는 것이 걸렸다면 오독이므로 전체는 보지 않는다.
     */
    fun matchGift(
        packs: List<PackData>,
        ocrText: String,
        preferPackId: String? = null,
        floor: Int? = null,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        if (preferPackId != null) {
            packs.firstOrNull { it.packId == preferPackId }?.let { pack ->
                matchGiftIn(listOf(pack), ocrText)?.let { return it }
            }
        }
        val pool = giftPoolForFloor(packs, floor, difficulty = difficulty)
        return matchGiftIn(pool ?: packs, ocrText)
    }

    /** 보유 목록 전용. 지나온 층 전체에서 나올 수 있는 것만 본다. */
    fun matchGiftFromOwnedList(
        packs: List<PackData>,
        ocrText: String,
        preferPackId: String?,
        floor: Int?,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): GiftData? {
        if (preferPackId != null) {
            packs.firstOrNull { it.packId == preferPackId }?.let { pack ->
                matchGiftIn(listOf(pack), ocrText)?.let { return it }
            }
        }
        val pool = giftPoolForFloor(packs, floor, upTo = true, difficulty = difficulty) ?: packs
        matchGiftIn(pool, ocrText)?.let { return it }
        // 관측으로 가져갔거나 앞 층에서 얻은 다른 팩 기프트는 위 후보에 없을 수 있다
        // (인식 성적표: 2층에서 '붉게 얽힌 거미집' 을 또렷이 읽고도 못 맞춤).
        // 이름판에는 고른 기프트 이름만 크게 쓰여 있으므로, 전체 팩에서 글자가
        // 그대로 같을 때만 받는다. 비슷한 이름으로 잘못 맞추는 일은 없게 한다.
        val flat = ocrText.replace(NON_NAME_CHARS, "")
        if (flat.length < 2) return null
        return packs.asSequence().flatMap { it.gifts.asSequence() }
            .firstOrNull { it.name.replace(NON_NAME_CHARS, "") == flat }
    }

    /**
     * 그 층에 나올 수 있는 팩들. 층을 모르거나 걸러지지 않으면 null.
     *
     * upTo 를 주면 '1 층부터 그 층까지' 중 어디서든 나올 수 있는 팩을 모은다.
     * 보유 목록에는 지나온 층의 기프트가 함께 들어 있어 지금 층만으로는
     * 좁힐 수 없기 때문이다. 3 층이면 265 개가 60 개로 줄어든다.
     */
    fun giftPoolForFloor(
        packs: List<PackData>,
        floor: Int?,
        upTo: Boolean = false,
        difficulty: Difficulty = Difficulty.UNKNOWN
    ): List<PackData>? {
        if (floor == null) return null
        val pool = packs.filter { pack ->
            val fl = PackRules.floorsOf(pack, difficulty)
            when {
                fl.isEmpty() -> true
                upTo -> fl.any { it <= floor }
                else -> floor in fl
            }
        }
        return pool.takeIf { it.isNotEmpty() && it.size < packs.size }
    }

    /** 이름 뒤에 붙은 한자 표기. '본국검보[本國劍譜]', '덕목 - 지(智)' */
    private val HANJA_TAIL = Regex("""[\[(][\u4E00-\u9FFF]+[\])]$""")

    /**
     * 한자가 붙은 이름을 읽은 글자인지. 한글 인식기는 한자를 매번 다른 글자로 읽으므로
     * ('본국검보[추원', '본국검보[추u') 한글 부분으로 시작하면 맞는 것으로 본다. 그 한글로
     * 시작하는 다른 기프트는 없다(StrictMatchTest 가 전체 목록으로 확인한다).
     */
    fun readsHanjaName(gift: GiftData, normalizedRead: String): Boolean {
        val tail = HANJA_TAIL.find(gift.name) ?: return false
        return normalizedRead.startsWith(normalize(gift.name.substring(0, tail.range.first)))
    }

    /**
     * 이름과 똑같이 읽은 것이나 다름없는지. 획득 이름판은 이름 하나뿐이라, 다섯 글자 이상에서
     * 한 글자의 자모 하나만 틀리고(닳→닮, 뷸→불, 톱→톰) 다른 모든 기프트 이름과는 세 글자
     * 이상 다르면 다른 기프트를 잘못 읽은 것일 수 없다. 숫자·영문이 다르면 인정하지 않는다
     * (제 1종/5종, 타입 E/L).
     */
    fun isNearExact(gift: GiftData, all: List<GiftData>, ocrText: String): Boolean {
        val read = normalize(ocrText.replace("\n", ""))
        if (read.length < 5) return false
        if ((listOf(gift.name) + gift.aliases).none { oneJamoOff(normalize(it), read) }) return false
        return all.none { g ->
            g.id != gift.id && normalize(g.name) != normalize(gift.name) &&
                (listOf(g.name) + g.aliases).any { levenshtein(normalize(it), read) < 3 }
        }
    }

    /** 길이가 같고, 한 글자만 다르고, 그 글자도 초성·중성·종성 중 하나만 다른지 */
    private fun oneJamoOff(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        val at = a.indices.filter { a[it] != b[it] }.singleOrNull() ?: return false
        val x = a[at].code - 0xAC00
        val y = b[at].code - 0xAC00
        if (x !in 0 until 11172 || y !in 0 until 11172) return false
        return listOf(x / 588 != y / 588, x % 588 / 28 != y % 588 / 28, x % 28 != y % 28).count { it } == 1
    }

    /**
     * 엄격한 대조. 기호·공백을 뺀 글자가 이름(별칭)과 그대로 같으면 (기프트, true).
     * 아니면 다섯 글자 이상인 이름 중 한 글자만 다른 것이 딱 하나일 때 (기프트, false).
     * 여러 줄로 읽혔으면 줄을 이어 붙인 글자로 본다(이름판은 이름 하나뿐이다).
     */
    fun matchStrict(gifts: List<GiftData>, ocrText: String): Pair<GiftData, Boolean>? {
        val read = normalize(ocrText.replace("\n", ""))
        if (read.length < 2) return null
        gifts.firstOrNull { readsHanjaName(it, read) }?.let { return it to true }
        var near: GiftData? = null
        var nearCount = 0
        for (g in gifts) {
            for (cand in (listOf(g.name) + g.aliases).map { normalize(it) }) {
                if (cand.isEmpty()) continue
                if (cand == read) return g to true
                if (cand.length >= 5 && kotlin.math.abs(cand.length - read.length) <= 1 &&
                    levenshtein(cand, read) <= 1
                ) {
                    if (near?.id != g.id) nearCount++
                    near = g
                }
            }
        }
        return if (nearCount == 1 && near != null) near to false else null
    }

    fun matchGiftIn(packs: List<PackData>, ocrText: String): GiftData? {
        val normFull = normalize(ocrText)
        val lines = ocrText.lines().map { normalize(it) }.filter { it.length >= 2 }
        if (normFull.length < 2) return null
        // 아래 '이름이 들어 있으면' 보다 먼저 본다. '절차탁마(切磋琢磨)' 안에는 '탁마' 가 들어 있다.
        packs.asSequence().flatMap { it.gifts.asSequence() }
            .firstOrNull { g -> lines.any { readsHanjaName(g, it) } }?.let { return it }

        var bestGift: GiftData? = null
        var bestScore = Int.MAX_VALUE

        for (pack in packs) {
            for (gift in pack.gifts) {
                val candidates = (listOf(gift.name) + gift.aliases).map { normalize(it) }
                for (cand in candidates) {
                    if (cand.isEmpty()) continue
                    if (normFull.contains(cand)) return gift
                    // 긴 이름은 이름판에서 두 줄로 나뉜다('강제 얽힘 시권스 / 장치').
                    // 줄마다 비교하면 오독 한 글자에 남은 줄 길이까지 더해져 놓치므로
                    // 이어 붙인 글자와도 비교한다.
                    if (lines.size > 1 && cand.length >= 6 && longEnough(normFull, cand)) {
                        val dist = levenshtein(normFull, cand)
                        if (dist <= 2 && dist < bestScore) {
                            bestScore = dist
                            bestGift = gift
                        }
                    }
                    for (line in lines) {
                        if (!longEnough(line, cand)) continue
                        val dist = levenshtein(line, cand)
                        val maxAllowed = fuzzyAllowance(cand)
                        if (dist <= maxAllowed && dist < bestScore) {
                            bestScore = dist
                            bestGift = gift
                        }
                    }
                }
            }
        }
        return bestGift
    }

    /**
     * 비슷한 이름으로 맞출 때 허용하는 글자 차이. 두 글자 이름은 한 글자만 틀려도 반이
     * 틀린 것이라 정확히 같아야 한다(제보 12/21: 하늘색 이름판 '평등' 팝업이 두 글자 이름
     * '담요' 로 맞춰졌다). 세·네 글자는 1, 다섯 글자 이상은 2.
     */
    internal fun fuzzyAllowance(cand: String): Int = when {
        cand.length <= 2 -> 0
        cand.length <= 4 -> 1
        else -> 2
    }

    /**
     * 읽은 글자가 이름 길이의 60% 이상인지. 이름판 일부만 읽힌 짧은 조각('을')을 긴 이름에
     * 갖다 붙이지 않는다. 인식 성적표에서 비슷한 이름으로 바르게 고친 7번(장포검→창포검,
     * 힐향도래→혈향도래 등)은 모두 글자 수가 같거나 하나 차이다.
     */
    internal fun longEnough(read: String, cand: String): Boolean = read.length * 10 >= cand.length * 6

    /**
     * 이 게임 글꼴에서 ML Kit 이 늘 헷갈리는 글자를 하나로 모은 비교용 글자.
     * 'ㅌ' 을 'ㄹ' 로 읽고 그 밑 'ㅓ' 를 'ㅕ' 로 읽는다('랜턴'→'랜련', '털방울'→'렬방울',
     * '타입'→'라입', 12/22 진단). 초성 ㄹ·ㅌ 을 ㄹ 로, 그 뒤 ㅕ 를 ㅓ 로 바꾸고 띄어쓰기·
     * 문장부호를 뺀다. 2026-12 기프트 전체에서 이 글자로 겹치는 이름은 없다.
     */
    fun confusableKey(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val o = ch.code
            if (o in 0xAC00..0xD7A3) {
                val v = o - 0xAC00
                var ini = v / 588
                var med = (v % 588) / 28
                val fin = v % 28
                if (ini == 5 || ini == 16) {          // ㄹ, ㅌ
                    ini = 5
                    if (med == 6) med = 4             // ㅕ → ㅓ
                }
                sb.append((0xAC00 + ini * 588 + med * 28 + fin).toChar())
            } else if (ch.isLetterOrDigit()) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** [line] 안에서 [cand] 와 같은 길이로 자른 조각 가운데 가장 가까운 거리. 4글자 미만은 안 본다. */
    private fun windowDistance(line: String, cand: String): Int {
        if (cand.length < 4 || line.length <= cand.length) return Int.MAX_VALUE
        var best = Int.MAX_VALUE
        for (start in 0..line.length - cand.length) {
            best = minOf(best, levenshtein(line.substring(start, start + cand.length), cand))
        }
        return best
    }

    private val lineRegex = Regex("""(.?)호[선센션]""")

    /** '6호선염오' -> ('6', '염오'). 호선 뒤에 한글 부제가 두 글자 이상 없으면 null. */
    private fun lineSuffix(normalized: String): Pair<Char?, String>? {
        val m = lineRegex.find(normalized) ?: return null
        val suffix = normalized.substring(m.range.last + 1)
            .dropWhile { it !in '가'..'힣' }
            .filter { it in '가'..'힣' || it.isDigit() }
        if (suffix.count { it in '가'..'힣' } < 2) return null
        return m.groupValues[1].firstOrNull()?.takeIf { it.isDigit() } to suffix
    }

    private fun matchLinePackBySubtitle(packs: List<PackData>, line: String): PackData? {
        val (digit, suffix) = lineSuffix(line) ?: return null
        var best = Int.MAX_VALUE
        var hits = mutableListOf<PackData>()
        for (pack in packs) {
            val (_, subtitle) = lineSuffix(normalize(pack.packName)) ?: continue
            val dist = if (suffix.contains(subtitle)) 0 else levenshtein(suffix, subtitle)
            if (dist > (if (subtitle.length <= 3) 1 else 2)) continue
            if (dist < best) { best = dist; hits = mutableListOf() }
            if (dist == best) hits.add(pack)
        }
        if (hits.size == 1) return hits[0]
        // '2호선 - 종착역' / '3호선 - 종착역' 처럼 부제가 같으면 그때는 숫자로 가른다.
        return hits.singleOrNull { lineSuffix(normalize(it.packName))?.first == digit }
    }

    fun normalize(text: String): String =
        text.replace(Regex("""[\s·•.,:;'"!?()\[\]-]"""), "").lowercase()

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }
}
