package com.limbus.giftoverlay.model

import com.google.gson.annotations.SerializedName

/**
 * 한 층에서 무엇을 골랐고 무엇을 먹었는지.
 *
 * packId 가 null 인 경우가 있다. 팩 이름 OCR 이 그 층에서 한 번도 안 잡힌 경우인데,
 * 기프트는 먹었을 수 있으므로 층 자체를 버리지 않고 팩만 비워 둔다.
 */
data class FloorEntry(
    @SerializedName("floor") val floor: Int,
    @SerializedName("pack_id") val packId: String? = null,
    @SerializedName("gift_ids") val giftIds: List<String> = emptyList(),
    /**
     * 이 층에 처음 들어선 시각. 판 시작으로부터 흐른 밀리초다.
     * -1 이면 시각을 못 남긴 옛 기록이다.
     */
    @SerializedName("entered_at") val enteredAtMs: Long = -1L
)

/**
 * 거울던전 한 판의 기록.
 *
 * 1층 진입이 잡히면 바로 만들어지고, 판이 도는 동안 계속 덮어쓴다.
 * 중간에 게임을 나가면 '끝'은 감지되지 않으므로 cleared 가 false 로 남고,
 * elapsedMs 에는 마지막으로 저장된 시점까지의 시간이 들어 있다.
 */
data class RunRecord(
    @SerializedName("id") val id: String,
    /** "루트 1 #3" 처럼 루트 이름 뒤에 같은 루트 안에서의 회차가 붙는다. */
    @SerializedName("title") val title: String,
    @SerializedName("route_name") val routeName: String,
    /** 목록 정렬용 벽시계 시각 */
    @SerializedName("started_at") val startedAtEpochMs: Long,
    /** 클리어했으면 클리어까지, 아니면 마지막으로 측정된 시간 */
    @SerializedName("elapsed_ms") val elapsedMs: Long,
    @SerializedName("cleared") val cleared: Boolean = false,
    @SerializedName("floors") val floors: List<FloorEntry> = emptyList(),
    /** 이 판의 인격 그림을 잘라 둔 파일 이름. 없으면 아직 못 찍었다. */
    @SerializedName("party_image") val partyImage: String? = null,
    /**
     * 그 파일이 덱 편성 화면에서 뜬 6x2 격자이면 true.
     * false 이거나 없으면 예전처럼 하단 인격 바를 가로로 길게 자른 한 줄이다.
     * 두 형식은 칸 크기가 네 배 차이라 자르는 방법이 다르다.
     */
    @SerializedName("party_grid") val partyGrid: Boolean = false,
    /** 판을 시작할 때 관측으로 가져간 기프트(observation.json 의 게임 id). 예전 기록엔 없다. */
    @SerializedName("observed_gifts") private val observedRaw: List<String>? = null
) {
    val observedGifts: List<String> get() = observedRaw ?: emptyList()

    /** 층 번호 순으로 정렬된 층 목록. 저장 순서에 기대지 않는다. */
    fun floorsInOrder(): List<FloorEntry> = floors.sortedBy { it.floor }

    fun totalGiftCount(): Int = floors.sumOf { it.giftIds.size }

    /** 이 판이 끝난 층(기록된 가장 높은 층). 층이 하나도 없으면 null. */
    fun lastFloor(): Int? = floors.maxOfOrNull { it.floor }

    /**
     * 끝난 층으로 정한 클리어 여부. 5층(노말·하드), 10층·15층(하드)에서 끝났으면 클리어,
     * 그 밖(1~4, 6~9, 11~14층)에서 끝났으면 중단이다.
     *
     * 저장된 [cleared] 는 판이 끝나는 화면을 봤는지라서, 2층에서 나와도 클리어로
     * 남는 경우가 있었다. 보여 줄 때는 이것을 쓴다. 옛 기록에도 그대로 맞는다.
     */
    fun clearedByFloor(): Boolean = lastFloor() in CLEAR_FLOORS

    /**
     * 층마다 머문 시간. 바로 다음 층에 들어선 시각과의 차이이고,
     * 마지막 층은 판이 끝난 시각까지다.
     *
     * 진입 시각이 없는 층은 랩이 없다. 바로 다음 층의 시각이 없을 때도
     * 랩이 없는 것으로 친다. 빈 층을 건너뛰고 재면 두 층이 합쳐진 값이
     * 나와서, 없는 값을 비워 두는 쪽이 낫다.
     */
    fun lapsByFloor(): Map<Int, Long?> {
        val ordered = floorsInOrder()
        return ordered.mapIndexed { index, entry ->
            val start = entry.enteredAtMs
            if (start < 0L) return@mapIndexed entry.floor to null
            val next = ordered.getOrNull(index + 1)
            val end = when {
                next == null -> elapsedMs                 // 마지막 층
                next.enteredAtMs >= 0L -> next.enteredAtMs
                else -> return@mapIndexed entry.floor to null
            }
            val lap = end - start
            entry.floor to (if (lap > 0L) lap else null)
        }.toMap()
    }

    companion object {
        /** 여기서 끝나면 클리어인 층. 노말은 5층까지, 하드는 5·10·15층이 구간 끝이다. */
        val CLEAR_FLOORS = setOf(5, 10, 15)

        /** 층별 랩. 'LAP : MM:SS', 한 시간을 넘으면 'LAP : HH:MM:SS'. */
        fun formatLap(lapMs: Long): String {
            val total = (lapMs / 1000L).coerceAtLeast(0L)
            val hours = total / 3600L
            val minutes = (total % 3600L) / 60L
            val seconds = total % 60L
            return if (hours > 0L) {
                "LAP : %02d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "LAP : %02d:%02d".format(minutes, seconds)
            }
        }

        /** 총 소요시간. 언제나 HH:MM:SS. */
        fun formatTotal(elapsedMs: Long): String {
            val total = (elapsedMs / 1000L).coerceAtLeast(0L)
            return "%02d:%02d:%02d".format(total / 3600L, (total % 3600L) / 60L, total % 60L)
        }

        /** 한 시간을 넘으면 H:MM:SS, 아니면 MM:SS. */
        fun formatElapsed(elapsedMs: Long): String {
            val total = (elapsedMs / 1000L).coerceAtLeast(0L)
            val hours = total / 3600L
            val minutes = (total % 3600L) / 60L
            val seconds = total % 60L
            return if (hours > 0L) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%02d:%02d".format(minutes, seconds)
            }
        }
    }
}

data class RunRecordStore(
    @SerializedName("records") val records: List<RunRecord> = emptyList()
)
