package com.limbus.giftoverlay.data

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.limbus.giftoverlay.model.FloorPlan
import com.limbus.giftoverlay.model.PackData
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.model.Sinners
import com.limbus.giftoverlay.model.RoutePresetStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

class RoutePresetRepository(private val context: Context) {

    companion object {
        const val SLOT_COUNT = 15
        private const val PREFIX = "GDB1:"
        private const val MAX_CODE_CHARS = 6_000
        private const val MAX_INFLATED_BYTES = 32_768
        private const val MAX_PACKS = 100
        private val ALLOWED_MAX_FLOORS = setOf(5, 10, 15)
        private val HEADER_REGEX = Regex("^GDB(\\d+):(.*)$", RegexOption.IGNORE_CASE)
        /** 거던바 PC판(mango-star697/limbusmirrorbar)의 짧은 공유 코드. GDS 는 예전 이름 */
        private val COMPACT_HEADER_REGEX = Regex("^(GDS|GDB2):(.*)$", RegexOption.IGNORE_CASE)
        private val GDB3_HEADER_REGEX = Regex("^GDB3:(.*)$", RegexOption.IGNORE_CASE)
        private const val COMPACT_DEFAULT_NAME = "가져온 덱"
        private val BASE64URL_REGEX = Regex("^[A-Za-z0-9\\-_]+$")
        private val PACK_ID_REGEX = Regex("^[A-Za-z0-9_]{1,40}$")
        private val OBSERVED_ID_REGEX = Regex("^[0-9]{1,8}$")
        private const val MAX_OBSERVED = 3
        private val STRIP_INVISIBLE_REGEX = Regex("[\\s\\u200B\\u200C\\u200D\\u2060\\uFEFF]+")
        private val CONTROL_CHAR_REGEX = Regex("[\\p{Cntrl}]")
    }

    enum class DecodeError(val userMessage: String) {
        TOO_LARGE("코드가 너무 길어요"),
        NOT_A_CODE("거던바 공유 코드가 아니에요"),
        UNSUPPORTED_VERSION("더 새로운 코드예요. 앱을 업데이트해 주세요"),
        CORRUPTED("코드가 깨졌거나 일부가 빠졌어요"),
        INVALID_CONTENT("내용을 읽을 수 없어요"),
        UNKNOWN_PACK("모르는 팩이 있어요. 데이터를 업데이트해 주세요")
    }

    data class DecodeResult(
        val preset: RoutePreset? = null,
        val error: DecodeError? = null
    )

    private val gson = Gson()
    private val dataDir: File
        get() = File(context.getExternalFilesDir(null), "LimbusOverlay")
    private val routesFile: File
        get() = File(dataDir, "routes.json")

    fun loadStore(): RoutePresetStore {
        if (!dataDir.exists()) dataDir.mkdirs()
        val parsed = if (routesFile.exists()) {
            runCatching {
                gson.fromJson(routesFile.readText(Charsets.UTF_8), RoutePresetStore::class.java)
            }.getOrNull()
        } else null

        val rawSlots = parsed?.slots.orEmpty().associateBy { it.slotIndex }
        val normalized = (0 until SLOT_COUNT).map { idx ->
            rawSlots[idx]?.copy(slotIndex = idx) ?: RoutePreset(slotIndex = idx)
        }
        val selected = (parsed?.selectedSlotIndex ?: 0).coerceIn(0, SLOT_COUNT - 1)
        return RoutePresetStore(selectedSlotIndex = selected, slots = normalized)
    }

    private fun saveStore(store: RoutePresetStore) {
        if (!dataDir.exists()) dataDir.mkdirs()
        routesFile.writeText(gson.toJson(store), Charsets.UTF_8)
    }

    fun setSelectedSlotIndex(index: Int) {
        val store = loadStore()
        saveStore(store.copy(selectedSlotIndex = index.coerceIn(0, SLOT_COUNT - 1)))
    }

    fun getSlot(index: Int): RoutePreset {
        val store = loadStore()
        return store.slots.getOrElse(index.coerceIn(0, SLOT_COUNT - 1)) { RoutePreset(slotIndex = index) }
    }

    fun getSelectedPreset(): RoutePreset {
        val store = loadStore()
        return store.slots.getOrElse(store.selectedSlotIndex) { RoutePreset(slotIndex = 0) }
    }

    fun saveSlot(slotIndex: Int, preset: RoutePreset) {
        val idx = slotIndex.coerceIn(0, SLOT_COUNT - 1)
        val store = loadStore()
        val updated = store.slots.toMutableList()
        updated[idx] = preset.copy(slotIndex = idx)
        saveStore(store.copy(slots = updated))
    }

    fun saveReorderedSlots(reordered: List<RoutePreset>, selectedSlotIndex: Int) {
        val normalized = (0 until SLOT_COUNT).map { idx ->
            reordered.getOrNull(idx)?.copy(slotIndex = idx) ?: RoutePreset(slotIndex = idx)
        }
        saveStore(
            RoutePresetStore(
                selectedSlotIndex = selectedSlotIndex.coerceIn(0, SLOT_COUNT - 1),
                slots = normalized
            )
        )
    }

    fun getTargetGiftIdsForPack(preset: RoutePreset, packId: String?, currentFloor: Int?): Set<String> {
        if (packId.isNullOrBlank()) return emptySet()
        val floorMatch = currentFloor?.let { fl ->
            preset.floors.firstOrNull { it.floor == fl && it.packId == packId }
        }
        if (floorMatch != null) return floorMatch.giftIds.toSet()
        return preset.floors
            .filter { it.packId == packId }
            .flatMap { it.giftIds }
            .toSet()
    }

    /**
     * 공유 코드(GDB3). 층·목표 기프트·관측·스킬 개수를 숫자로 적어 GDB1 의 1/5 길이다.
     * 팩 번호표(packs.json 순서)에 없는 팩이 끼어 있으면 GDB1 로 만든다.
     */
    fun encodeShareCode(preset: RoutePreset, packRepo: PackRepository): String {
        val order = packRepo.getAllPacks().withIndex().associate { (i, p) -> p.packId to i }
        val plans = orderedPlans(preset)
        if (plans.isEmpty() || plans.any { it.packId !in order }) return encodeGdb1(preset, packRepo)
        val route = ShareCodec.Route(
            name = safeName(preset),
            maxFloor = if (preset.maxFloor in ALLOWED_MAX_FLOORS) preset.maxFloor else 15,
            packs = plans.map { fp ->
                ShareCodec.Pack(
                    index = order.getValue(fp.packId),
                    floor = fp.floor,
                    giftKeys = fp.giftIds.distinct().mapNotNull { ShareCodec.giftKey(it) }.distinct()
                )
            },
            observed = preset.observedGifts.filter { OBSERVED_ID_REGEX.matches(it) }
                .distinct().take(MAX_OBSERVED).map { it.toInt() },
            skills = if (preset.hasSkillCounts) (0 until Sinners.COUNT).map { preset.skillCountsOf(it) } else null
        )
        return ShareCodec.encodeGdb3(route)
    }

    /** PC판 거던바용 공유 코드(GDB2). 팩 목록만 담는다. 번호표에 없는 팩이 있으면 GDB1. */
    fun encodePcShareCode(preset: RoutePreset, packRepo: PackRepository): String {
        val order = packRepo.getAllPacks().withIndex().associate { (i, p) -> p.packId to i }
        val plans = orderedPlans(preset)
        if (plans.isEmpty() || plans.any { it.packId !in order }) return encodeGdb1(preset, packRepo)
        return ShareCodec.encodeGdb2(safeName(preset), plans.map { order.getValue(it.packId) })
    }

    private fun safeName(preset: RoutePreset): String =
        sanitizeText(preset.name, 30).ifBlank { "루트 ${preset.slotIndex + 1}" }

    /** GDB1 JSON 과 같은 순서·중복 처리: 층 순서, 같은 팩은 처음 것만, 최대 100개 */
    private fun orderedPlans(preset: RoutePreset): List<FloorPlan> {
        val seen = mutableSetOf<String>()
        return preset.floors.sortedBy { it.floor }
            .filter { PACK_ID_REGEX.matches(it.packId) && seen.add(it.packId) }
            .take(MAX_PACKS)
    }

    /**
     * GDB1 명세(SPEC.md)대로 JSON -> zlib -> +CRC32(4B BE) -> Base64URL(no pad) -> "GDB1:" 인코딩
     * 층(f)/목표에깊(g)/최대층(m)은 명세 §9의 추가 키로 담는다.
     */
    private fun encodeGdb1(preset: RoutePreset, packRepo: PackRepository): String {
        val jsonBytes = buildGdb1Json(preset, packRepo).toByteArray(Charsets.UTF_8)

        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(jsonBytes)
        deflater.finish()
        val compressedOut = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) compressedOut.write(buf, 0, n)
        }
        deflater.end()
        val zBytes = compressedOut.toByteArray()

        val crc = CRC32().apply { update(zBytes) }.value
        val withCrc = ByteArray(zBytes.size + 4)
        System.arraycopy(zBytes, 0, withCrc, 0, zBytes.size)
        withCrc[zBytes.size] = ((crc ushr 24) and 0xFF).toByte()
        withCrc[zBytes.size + 1] = ((crc ushr 16) and 0xFF).toByte()
        withCrc[zBytes.size + 2] = ((crc ushr 8) and 0xFF).toByte()
        withCrc[zBytes.size + 3] = (crc and 0xFF).toByte()

        val b64 = Base64.encodeToString(
            withCrc,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        return PREFIX + b64
    }

    fun encodeJson(preset: RoutePreset, packRepo: PackRepository): String = buildGdb1Json(preset, packRepo)

    private fun buildGdb1Json(preset: RoutePreset, packRepo: PackRepository): String {
        val safeName = sanitizeText(preset.name, 30).ifBlank { "루트 ${preset.slotIndex + 1}" }
        val root = JSONObject()
        root.put("v", 1)
        root.put("n", safeName)
        root.put("m", if (preset.maxFloor in ALLOWED_MAX_FLOORS) preset.maxFloor else 15)

        val arr = JSONArray()
        val seenIds = mutableSetOf<String>()
        for (fp in preset.floors.sortedBy { it.floor }) {
            if (!PACK_ID_REGEX.matches(fp.packId)) continue
            if (!seenIds.add(fp.packId)) continue
            val item = JSONObject()
            item.put("i", fp.packId)
            val title = sanitizeText(packRepo.getPackById(fp.packId)?.packName, 40)
            if (title.isNotEmpty()) {
                item.put("t", title)
            }
            item.put("f", fp.floor)
            if (fp.giftIds.isNotEmpty()) {
                val gArr = JSONArray()
                fp.giftIds.distinct().forEach { gArr.put(it) }
                item.put("g", gArr)
            }
            arr.put(item)
            if (arr.length() >= MAX_PACKS) break
        }
        root.put("p", arr)
        // 관측 기프트. 예전 앱은 모르는 키를 건너뛰므로 코드 버전은 그대로 둔다.
        val observed = preset.observedGifts.filter { OBSERVED_ID_REGEX.matches(it) }.distinct().take(MAX_OBSERVED)
        if (observed.isNotEmpty()) {
            root.put("o", JSONArray().apply { observed.forEach { put(it) } })
        }
        // 수감자별 스킬 갯수. 수감자 순서로 12칸, 칸마다 "321" 처럼 세 자리, 안 정했으면 "".
        if (preset.hasSkillCounts) {
            root.put("k", JSONArray().apply {
                for (i in 0 until Sinners.COUNT) {
                    put(preset.skillCountsOf(i)?.joinToString("") ?: "")
                }
            })
        }
        return root.toString()
    }

    /**
     * GDB1 명세(SPEC.md §4)의 1~8단계 순서대로 엄격 검증하여 디코딩합니다.
     * 파일 가져오기 시 순수 GDB1 JSON("{...}")도 함께 허용합니다.
     */
    fun decodeShareCode(input: String, packRepo: PackRepository): DecodeResult {
        val trimmedRaw = input.trim()
        if (trimmedRaw.startsWith("{")) {
            if (trimmedRaw.toByteArray(Charsets.UTF_8).size > MAX_INFLATED_BYTES) {
                return DecodeResult(error = DecodeError.TOO_LARGE)
            }
            return parseGdb1Json(trimmedRaw, packRepo)
        }

        // 1단계: 공백·줄바꿈·보이지 않는 문자 제거
        val cleaned = STRIP_INVISIBLE_REGEX.replace(input, "")
        // 2단계: 길이 > 6,000자
        if (cleaned.length > MAX_CODE_CHARS) {
            return DecodeResult(error = DecodeError.TOO_LARGE)
        }
        GDB3_HEADER_REGEX.matchEntire(cleaned)?.let { m ->
            return decodeGdb3Code(m.groupValues[1], packRepo)
        }
        // PC판의 짧은 코드(GDB2:, 예전 GDS:)
        COMPACT_HEADER_REGEX.matchEntire(cleaned)?.let { m ->
            val legacy = m.groupValues[1].equals("GDS", ignoreCase = true)
            return decodeCompactCode(m.groupValues[2], packRepo, legacy)
        }
        // 3단계: GDB<숫자>: 형식 확인 (대소문자 무시)
        val match = HEADER_REGEX.matchEntire(cleaned)
            ?: return DecodeResult(error = DecodeError.NOT_A_CODE)
        // 4단계: 버전 숫자 확인
        val codeVer = match.groupValues[1].toIntOrNull()
            ?: return DecodeResult(error = DecodeError.UNSUPPORTED_VERSION)
        if (codeVer != 1) {
            return DecodeResult(error = DecodeError.UNSUPPORTED_VERSION)
        }
        // 5단계: Base64URL 문자 및 디코딩 검사
        val body = match.groupValues[2]
        if (body.isEmpty() || !BASE64URL_REGEX.matches(body)) {
            return DecodeResult(error = DecodeError.CORRUPTED)
        }
        val rawBytes = runCatching {
            Base64.decode(body, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        }.getOrNull() ?: return DecodeResult(error = DecodeError.CORRUPTED)

        if (rawBytes.size < 5) {
            return DecodeResult(error = DecodeError.CORRUPTED)
        }

        // 6단계: 마지막 4바이트 big-endian CRC32 검증
        val zLen = rawBytes.size - 4
        val zBytes = rawBytes.copyOfRange(0, zLen)
        val expectedCrc = ((rawBytes[zLen].toLong() and 0xFF) shl 24) or
            ((rawBytes[zLen + 1].toLong() and 0xFF) shl 16) or
            ((rawBytes[zLen + 2].toLong() and 0xFF) shl 8) or
            (rawBytes[zLen + 3].toLong() and 0xFF)
        val actualCrc = CRC32().apply { update(zBytes) }.value
        if (actualCrc != expectedCrc) {
            return DecodeResult(error = DecodeError.CORRUPTED)
        }

        // 7단계: zlib 해제 (32KB 초과 시 중단, 정상 종료 및 잔여 바이트 없음 확인)
        val inflateRes = inflateStrict(zBytes)
        if (inflateRes.error != null || inflateRes.text == null) {
            return DecodeResult(error = inflateRes.error ?: DecodeError.CORRUPTED)
        }

        // 8단계: JSON 파싱 및 스키마·제한값 검증
        return parseGdb1Json(inflateRes.text, packRepo)
    }

    private data class InflateResult(val text: String? = null, val error: DecodeError? = null)

    private fun inflateStrict(zBytes: ByteArray): InflateResult {
        val inflater = Inflater()
        return try {
            inflater.setInput(zBytes)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n > 0) {
                    total += n
                    if (total > MAX_INFLATED_BYTES) {
                        return InflateResult(error = DecodeError.TOO_LARGE)
                    }
                    out.write(buf, 0, n)
                } else {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        return InflateResult(error = DecodeError.CORRUPTED)
                    }
                }
            }
            if (inflater.remaining != 0) {
                return InflateResult(error = DecodeError.CORRUPTED)
            }
            InflateResult(text = out.toString(Charsets.UTF_8.name()))
        } catch (_: Throwable) {
            InflateResult(error = DecodeError.CORRUPTED)
        } finally {
            inflater.end()
        }
    }

    private fun failureOf(e: ShareCodec.CodecException): DecodeError = when (e.failure) {
        ShareCodec.Failure.CORRUPTED -> DecodeError.CORRUPTED
        ShareCodec.Failure.UNSUPPORTED_VERSION -> DecodeError.UNSUPPORTED_VERSION
        ShareCodec.Failure.UNKNOWN_PACK -> DecodeError.UNKNOWN_PACK
    }

    /**
     * GDB3 를 읽어 GDB1 JSON 과 같은 모양으로 바꾼 뒤 같은 검사(parseGdb1Json)를 거친다.
     * 목표 기프트는 그 팩 안에서 키가 같은 기프트로 되돌린다. 없으면 버린다.
     */
    private fun decodeGdb3Code(body: String, packRepo: PackRepository): DecodeResult {
        val packs = packRepo.getAllPacks()
        val route = try {
            ShareCodec.decodeGdb3(body, packs.size)
        } catch (e: ShareCodec.CodecException) {
            return DecodeResult(error = failureOf(e))
        }
        val arr = JSONArray()
        for (p in route.packs) {
            val pack = packs[p.index]
            arr.put(JSONObject().apply {
                put("i", pack.packId)
                put("t", pack.packName)
                if (p.floor in 1..15) put("f", p.floor)
                val gifts = p.giftKeys.mapNotNull { key ->
                    pack.gifts.firstOrNull { ShareCodec.giftKey(it.id) == key }?.id
                }
                if (gifts.isNotEmpty()) put("g", JSONArray(gifts))
            })
        }
        val root = JSONObject().apply {
            put("v", 1)
            put("n", route.name.trim().ifEmpty { COMPACT_DEFAULT_NAME })
            put("m", route.maxFloor)
            put("p", arr)
            if (route.observed.isNotEmpty()) put("o", JSONArray(route.observed.map { it.toString() }))
            route.skills?.let { sk ->
                put("k", JSONArray(sk.map { it?.joinToString("") ?: "" }))
            }
        }
        return parseGdb1Json(root.toString(), packRepo)
    }

    /**
     * 거던바 PC판(mango-star697/limbusmirrorbar)의 짧은 공유 코드 GDB2(예전 GDS)를 읽는다.
     *
     * 팩 번호는 packs.json 의 팩 순서다. 이름이 비어 있으면 PC판처럼 '가져온 덱' 을 붙인다.
     * 층 정보는 없으므로 GDB1 에서 "f" 가 없을 때와 같이 적힌 순서대로 1층부터 놓인다.
     */
    private fun decodeCompactCode(body: String, packRepo: PackRepository, legacyCrc: Boolean): DecodeResult {
        val packs = packRepo.getAllPacks()
        val list = try {
            ShareCodec.decodeCompact(body, packs.size, legacyCrc)
        } catch (e: ShareCodec.CodecException) {
            return DecodeResult(error = failureOf(e))
        }
        val arr = JSONArray()
        for (n in list.indices) {
            val pack = packs[n]
            arr.put(JSONObject().apply {
                put("i", pack.packId)
                put("t", pack.packName)
            })
        }
        val root = JSONObject().apply {
            put("v", 1)
            put("n", list.name.trim().ifEmpty { COMPACT_DEFAULT_NAME })
            put("p", arr)
        }
        return parseGdb1Json(root.toString(), packRepo)
    }

    private fun parseGdb1Json(jsonStr: String, packRepo: PackRepository): DecodeResult {
        val root = runCatching { JSONObject(jsonStr) }.getOrNull()
            ?: return DecodeResult(error = DecodeError.INVALID_CONTENT)

        val vAny = root.opt("v")
        if (vAny !is Int) {
            return DecodeResult(error = DecodeError.INVALID_CONTENT)
        }
        if (vAny != 1) {
            return DecodeResult(error = DecodeError.UNSUPPORTED_VERSION)
        }

        val nameAny = root.opt("n")
        if (nameAny !is String || nameAny.isEmpty() || nameAny.length > 30 || CONTROL_CHAR_REGEX.containsMatchIn(nameAny)) {
            return DecodeResult(error = DecodeError.INVALID_CONTENT)
        }

        val pArr = root.optJSONArray("p")
            ?: return DecodeResult(error = DecodeError.INVALID_CONTENT)
        if (pArr.length() !in 1..MAX_PACKS) {
            return DecodeResult(error = DecodeError.INVALID_CONTENT)
        }

        val allPacks = packRepo.getAllPacks()
        val byId = allPacks.associateBy { it.packId }
        val byNormName = allPacks.associateBy { normalizeName(it.packName) }

        val optMaxFloor = root.optInt("m", -1)
        val inferredMax = when {
            optMaxFloor in ALLOWED_MAX_FLOORS -> optMaxFloor
            pArr.length() <= 5 -> 5
            pArr.length() <= 10 -> 10
            else -> 15
        }

        val plans = mutableListOf<FloorPlan>()
        val seenPackIds = mutableSetOf<String>()

        for (idx in 0 until pArr.length()) {
            val obj = pArr.optJSONObject(idx)
                ?: return DecodeResult(error = DecodeError.INVALID_CONTENT)
            val rawId = obj.opt("i")
            if (rawId !is String || !PACK_ID_REGEX.matches(rawId)) {
                return DecodeResult(error = DecodeError.INVALID_CONTENT)
            }
            val rawTitle = if (obj.has("t") && !obj.isNull("t")) {
                val tVal = obj.opt("t")
                if (tVal !is String || tVal.length > 40 || CONTROL_CHAR_REGEX.containsMatchIn(tVal)) {
                    return DecodeResult(error = DecodeError.INVALID_CONTENT)
                }
                tVal
            } else ""

            if (!seenPackIds.add(rawId)) continue

            // SPEC.md §6: 1) id 일치 -> 2) 정규화된 이름(t) 일치 -> 3) 미등록 id라도 목록 보존
            val resolvedPack: PackData? = byId[rawId]
                ?: rawTitle.takeIf { it.isNotBlank() }?.let { byNormName[normalizeName(it)] }
            val finalPackId = resolvedPack?.packId ?: rawId

            val floorNum = obj.optInt("f", idx + 1).coerceIn(1, 15)
            val validGiftIds = resolvedPack?.gifts?.map { it.id }?.toSet().orEmpty()
            val giftIds = mutableListOf<String>()
            val gArr = obj.optJSONArray("g")
            if (gArr != null) {
                for (gi in 0 until gArr.length()) {
                    val gid = gArr.optString(gi, "")
                    if (gid.isNotBlank() && (validGiftIds.isEmpty() || gid in validGiftIds)) {
                        giftIds.add(gid)
                    }
                }
            }

            plans.add(FloorPlan(floor = floorNum, packId = finalPackId, giftIds = giftIds.distinct()))
        }

        if (plans.isEmpty()) {
            return DecodeResult(error = DecodeError.INVALID_CONTENT)
        }

        val finalMaxFloor = maxOf(inferredMax, plans.maxOf { it.floor }).let {
            when {
                it <= 5 -> 5
                it <= 10 -> 10
                else -> 15
            }
        }

        val observed = mutableListOf<String>()
        root.optJSONArray("o")?.let { oArr ->
            for (oi in 0 until minOf(oArr.length(), MAX_OBSERVED)) {
                val id = oArr.optString(oi, "")
                if (OBSERVED_ID_REGEX.matches(id) && id !in observed) observed.add(id)
            }
        }

        var skillCounts: List<List<Int>?>? = null
        root.optJSONArray("k")?.let { kArr ->
            val parsed = (0 until Sinners.COUNT).map { i ->
                val raw = kArr.optString(i, "")
                if (raw.length == 3 && raw.all { it.isDigit() }) {
                    raw.map { it - '0' }.takeIf { Sinners.isValidSkills(it) }
                } else null
            }
            if (parsed.any { it != null }) skillCounts = parsed
        }

        return DecodeResult(
            preset = RoutePreset(
                slotIndex = 0,
                name = nameAny,
                maxFloor = finalMaxFloor,
                floors = plans.sortedBy { it.floor },
                observedRaw = observed.takeIf { it.isNotEmpty() },
                skillCountsRaw = skillCounts
            )
        )
    }

    private fun normalizeName(text: String): String =
        text.replace(Regex("""[\s·•.,:;'"!?()\[\]\-_]"""), "").lowercase()

    private fun sanitizeText(raw: String?, maxLen: Int): String =
        raw.orEmpty()
            .replace(CONTROL_CHAR_REGEX, "")
            .trim()
            .take(maxLen)
}
