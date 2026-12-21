package com.limbus.giftoverlay.data

import android.content.Context
import android.graphics.Bitmap
import com.google.gson.Gson
import com.limbus.giftoverlay.model.FloorEntry
import com.limbus.giftoverlay.model.RunRecord
import com.limbus.giftoverlay.model.RunRecordStore
import com.limbus.giftoverlay.util.SafeFile
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * 탐사 기록 저장소. 루트 프리셋과 같은 폴더에 JSON 으로 둔다.
 *
 * 서비스(기록 쓰기)와 액티비티(기록 읽기)가 서로 다른 프로세스는 아니지만
 * 생명주기가 달라 인스턴스를 공유하지 않는다. 그래서 메모리에 캐시하지 않고
 * 매번 파일을 읽는다. 기록이 최대 50개라 비용이 미미하다.
 */
class RunRecordRepository(private val context: Context) {

    companion object {
        /** 이보다 많아지면 오래된 것부터 밀어낸다. */
        const val MAX_RECORDS = 50

        /** 저장할 덱 이미지의 최대 가로 길이 */
        // 1080p 에서 덱 바 ROI 가 1728px 이다. 여기서 더 줄이면 인격 하나가
        // 53px 밖에 안 되므로 줄이지 않는다.
        const val PARTY_IMAGE_MAX_WIDTH = 1920

        private val TITLE_INDEX_REGEX = Regex("#(\\d+)\\s*$")

        /** 서비스와 화면이 같은 파일을 읽고 고쳐 쓰므로 한 번에 하나만 한다. */
        private val LOCK = Any()
    }

    private val gson = Gson()
    private val dataDir: File
        get() = File(context.getExternalFilesDir(null), "LimbusOverlay")
    private val recordsFile: File
        get() = File(dataDir, "run_records.json")

    /** 덱 인격 바를 잘라 둔 이미지들이 사는 곳 */
    private val imageDir: File
        get() = File(dataDir, "run_images")

    fun imageFile(name: String): File = File(imageDir, name)

    /**
     * 덱 인격 바를 JPEG 으로 저장하고 파일 이름을 돌려준다.
     * 기록 50판이 모두 이미지를 가져도 몇 MB 안에 들어오도록 가로 1080px 로 줄인다.
     */
    fun savePartyImage(recordId: String, bitmap: Bitmap): String? {
        if (!imageDir.exists() && !imageDir.mkdirs()) return null
        val name = "party_$recordId.jpg"
        val scaled = if (bitmap.width > PARTY_IMAGE_MAX_WIDTH) {
            val ratio = PARTY_IMAGE_MAX_WIDTH.toFloat() / bitmap.width
            Bitmap.createScaledBitmap(
                bitmap,
                PARTY_IMAGE_MAX_WIDTH,
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val ok = runCatching {
            FileOutputStream(File(imageDir, name)).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
        }.getOrDefault(false)
        if (scaled !== bitmap) scaled.recycle()
        return if (ok) name else null
    }

    /** 최근에 시작한 판이 먼저 오도록 정렬해서 돌려준다. */
    fun all(): List<RunRecord> = synchronized(LOCK) {
        val parsed = SafeFile.readOrQuarantine(recordsFile) {
            gson.fromJson(it, RunRecordStore::class.java)
        } ?: return emptyList()
        return parsed.records.orEmpty()
            .map { it.withoutUnrecorded() }
            .sortedByDescending { it.startedAtEpochMs }
    }

    fun findById(id: String): RunRecord? = all().firstOrNull { it.id == id }

    /**
     * 새 판을 시작하고 그 기록을 돌려준다.
     * 제목은 같은 루트 이름 안에서 가장 큰 번호 다음을 쓴다. #1 이 있으면 #2 가 된다.
     */
    fun startRun(routeName: String, observedGifts: List<String> = emptyList()): RunRecord {
        val name = routeName.ifBlank { "이름 없는 루트" }
        val nextIndex = all()
            .filter { it.routeName == name }
            .mapNotNull { TITLE_INDEX_REGEX.find(it.title)?.groupValues?.get(1)?.toIntOrNull() }
            .maxOrNull()
            ?.plus(1)
            ?: 1

        val record = RunRecord(
            id = UUID.randomUUID().toString(),
            title = "$name #$nextIndex",
            routeName = name,
            startedAtEpochMs = System.currentTimeMillis(),
            elapsedMs = 0L,
            cleared = false,
            floors = emptyList(),
            observedRaw = observedGifts.takeIf { it.isNotEmpty() },
            mapSeen = false
        )
        save(record)
        return record
    }

    /** 같은 id 가 있으면 덮어쓰고, 없으면 새로 넣는다. */
    fun save(record: RunRecord) = synchronized(LOCK) {
        val merged = (listOf(record) + all().filter { it.id != record.id })
            .sortedByDescending { it.startedAtEpochMs }
            .take(MAX_RECORDS)
        writeAll(merged)
    }

    fun delete(id: String) = synchronized(LOCK) {
        writeAll(all().filter { it.id != id })
    }

    /**
     * 1층 지도를 보기 전에 끝난 판의 기록을 지운다. 판이 도는 중이 아닐 때(서비스가
     * 새로 뜰 때) 부른다. 앱이 꺼져 끝을 못 본 판도 여기서 치운다.
     */
    fun deleteRunsWithoutMap() = synchronized(LOCK) {
        val all = all()
        val kept = all.filter { it.mapSeen != false }
        if (kept.size != all.size) writeAll(kept)
    }

    fun deleteAll() = synchronized(LOCK) {
        writeAll(emptyList())
    }

    private fun writeAll(records: List<RunRecord>) {
        if (!dataDir.exists()) dataDir.mkdirs()
        runCatching {
            SafeFile.writeText(recordsFile, gson.toJson(RunRecordStore(records)))
        }
        // 기록에서 떨어져 나간 이미지는 같이 치운다.
        // 삭제와 50판 밀어내기 양쪽이 이 한 곳으로 처리된다.
        runCatching {
            val kept = records.mapNotNull { it.partyImage }.toSet()
            imageDir.listFiles()?.forEach { if (it.name !in kept) it.delete() }
        }
    }

    /**
     * 층 정보를 합쳐 넣는다. 같은 층을 다시 쓰면 팩은 새 값으로 바뀌고
     * 기프트는 기존 목록에 더해진다(중복은 제거). 한 층을 여러 번 지나며
     * 기프트를 나눠 먹는 경우가 있어서다.
     */
    fun mergeFloor(
        record: RunRecord,
        floor: Int,
        packId: String?,
        giftIds: Collection<String>,
        elapsedMs: Long = -1L,
        source: String? = null
    ): RunRecord {
        val existing = record.floors.firstOrNull { it.floor == floor }
        val oldSources = existing?.giftSources.orEmpty()
        val newSources = if (source == null) emptyMap()
        else giftIds.filter { it !in oldSources && it !in existing?.giftIds.orEmpty() }.associateWith { source }
        val mergedEntry = FloorEntry(
            floor = floor,
            packId = packId ?: existing?.packId,
            giftIds = (existing?.giftIds.orEmpty() + giftIds).distinct()
                .filterNot { it in RunRecord.UNRECORDED_GIFT_IDS },
            // 진입 시각은 그 층을 처음 본 순간 한 번만 박는다.
            // 한 층을 여러 번 지나도 처음 들어선 시각이 랩의 시작이다.
            enteredAtMs = existing?.enteredAtMs?.takeIf { it >= 0L } ?: elapsedMs,
            giftSources = (oldSources + newSources).ifEmpty { null }
        )
        val others = record.floors.filter { it.floor != floor }
        return record.copy(floors = (others + mergedEntry).sortedBy { it.floor })
    }

    /**
     * 잘못 읽어 올라갔던 층([from])의 기록을 바로잡은 층([to])으로 옮긴다. 기프트와 경로는
     * 합치고, 팩·들어온 시각은 바로잡은 층 것이 있으면 그것을 쓴다.
     */
    fun moveFloor(record: RunRecord, from: Int, to: Int): RunRecord {
        val wrong = record.floors.firstOrNull { it.floor == from } ?: return record
        val right = record.floors.firstOrNull { it.floor == to }
        val merged = FloorEntry(
            floor = to,
            packId = right?.packId ?: wrong.packId,
            giftIds = ((right?.giftIds.orEmpty()) + wrong.giftIds).distinct(),
            enteredAtMs = right?.enteredAtMs?.takeIf { it >= 0L } ?: wrong.enteredAtMs,
            giftSources = (wrong.giftSources.orEmpty() + right?.giftSources.orEmpty()).ifEmpty { null }
        )
        val others = record.floors.filter { it.floor != from && it.floor != to }
        return record.copy(floors = (others + merged).sortedBy { it.floor })
    }

    /** 기록에서 기프트 하나를 뺀다(사용자가 안 먹었다고 고른 것). */
    fun removeGift(record: RunRecord, floor: Int, giftId: String): RunRecord = record.copy(
        floors = record.floors.map { e ->
            if (e.floor != floor) e
            else e.copy(giftIds = e.giftIds - giftId, giftSources = e.giftSources?.minus(giftId)?.ifEmpty { null })
        }
    )
}
