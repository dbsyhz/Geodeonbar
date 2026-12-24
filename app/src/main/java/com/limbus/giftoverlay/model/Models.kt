package com.limbus.giftoverlay.model

import com.google.gson.annotations.SerializedName

data class PackConfig(
    @SerializedName("version") val version: Int = 1,
    @SerializedName("packs") val packs: List<PackData> = emptyList()
)

data class PackData(
    @SerializedName("pack_id") val packId: String,
    @SerializedName("pack_name") val packName: String,
    @SerializedName("aliases") val aliases: List<String> = emptyList(),
    /** 노말과 하드를 합친 층. 난이도를 아직 모를 때 쓴다. */
    @SerializedName("floors") val floors: List<Int> = emptyList(),
    // Gson 은 생성자를 거치지 않고 필드를 채우므로, 없는 키는 기본값이 아니라
    // null 이 된다. 이 두 칸이 없던 때의 packs.json 이 기기에 남아 있을 수
    // 있어서 null 을 받을 수 있게 두고, 읽을 때 빈 목록으로 바꾼다.
    @SerializedName("floors_normal") private val floorsNormalRaw: List<Int>? = null,
    @SerializedName("floors_hard") private val floorsHardRaw: List<Int>? = null,
    @SerializedName("gifts") val gifts: List<GiftData> = emptyList(),
    @SerializedName("pack_image") val packImage: String? = null,
    /** 히든 팩. 미리 고를 수 없으니 루트 프리셋 목록에만 안 나온다. 인식·기록은 똑같이 한다. */
    @SerializedName("hidden") val hidden: Boolean = false
) {
    val floorsNormal: List<Int> get() = floorsNormalRaw ?: emptyList()
    val floorsHard: List<Int> get() = floorsHardRaw ?: emptyList()
}

/** 거울던전 난이도. 층마다 나오는 팩이 다르다. */
enum class Difficulty { UNKNOWN, NORMAL, HARD }

data class GiftData(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("aliases") val aliases: List<String> = emptyList(),
    @SerializedName("icon") val icon: String = ""
)

data class FloorPlan(
    @SerializedName("floor") val floor: Int,
    @SerializedName("pack_id") val packId: String,
    @SerializedName("gift_ids") val giftIds: List<String> = emptyList()
)

data class RoutePreset(
    @SerializedName("slot_index") val slotIndex: Int = 0,
    @SerializedName("name") val name: String = "",
    @SerializedName("max_floor") val maxFloor: Int = 15,
    /**
     * 이 루트가 어느 난이도용인지. 비어 있으면 이 칸이 생기기 전에 만든 루트다.
     * Gson 이 없는 키를 null 로 두므로 null 을 받을 수 있게 둔다.
     */
    @SerializedName("difficulty") private val difficultyRaw: String? = null,
    @SerializedName("floors") val floors: List<FloorPlan> = emptyList(),
    /** 판을 시작할 때 관측으로 미리 가져가는 기프트. observation.json 의 게임 id 다. */
    @SerializedName("observed_gifts") private val observedRaw: List<String>? = null,
    /**
     * 수감자별 1·2·3스킬 목표 갯수. 수감자 번호 순서로 12칸이고, 정하지 않은
     * 수감자는 null 이다. 상점에서 수감자 초상화 위에 띄운다.
     */
    @SerializedName("skill_counts") private val skillCountsRaw: List<List<Int>?>? = null
) {
    val difficulty: String get() = difficultyRaw ?: ""
    val observedGifts: List<String> get() = observedRaw ?: emptyList()

    /** 그 수감자의 목표 갯수. 정하지 않았거나 합이 6 이 아니면 null. */
    fun skillCountsOf(sinner: Int): List<Int>? =
        skillCountsRaw?.getOrNull(sinner)?.takeIf { Sinners.isValidSkills(it) }

    val hasSkillCounts: Boolean get() = (0 until Sinners.COUNT).any { skillCountsOf(it) != null }
}

data class RoutePresetStore(
    @SerializedName("selected_slot_index") val selectedSlotIndex: Int = 0,
    @SerializedName("slots") val slots: List<RoutePreset> = emptyList()
)

data class RunState(
    val currentFloor: Int? = null,
    val currentPackId: String? = null,
    val acquiredGiftIds: Set<String> = emptySet()
)

/**
 * 게임이 판 시작 때 관측창에 띄우는 기프트 목록(observation.json).
 *
 * packs.json 과 따로 둔다. 설치된 예전 앱은 main 의 packs.json 을 받아 쓰므로
 * 여기 기프트를 팩 하나로 끼워 넣으면 예전 앱이 그걸 테마팩으로 본다.
 * Gson 은 없는 키를 null 로 채우므로 모두 null 을 받게 두고 읽을 때 메운다.
 */
data class ObservationConfig(
    @SerializedName("version") val version: Int = 0,
    @SerializedName("season") val season: Int = 0,
    @SerializedName("max_select") private val maxSelectRaw: Int? = null,
    @SerializedName("starlight_costs") private val costsRaw: List<Int>? = null,
    @SerializedName("groups") private val groupsRaw: List<ObservationGroup>? = null,
    @SerializedName("gifts") private val giftsRaw: List<ObservationGift>? = null
) {
    val maxSelect: Int get() = maxSelectRaw?.takeIf { it > 0 } ?: 3
    val starlightCosts: List<Int> get() = costsRaw ?: emptyList()
    val groups: List<ObservationGroup> get() = groupsRaw ?: emptyList()
    val gifts: List<ObservationGift> get() = giftsRaw ?: emptyList()
}

data class ObservationGroup(
    @SerializedName("keyword") private val keywordRaw: String? = null,
    @SerializedName("label") private val labelRaw: String? = null,
    @SerializedName("gifts") private val giftsRaw: List<String>? = null
) {
    val keyword: String get() = keywordRaw ?: ""
    val label: String get() = labelRaw ?: keyword
    val giftIds: List<String> get() = giftsRaw ?: emptyList()
}

data class ObservationGift(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("name_en") private val nameEnRaw: String? = null,
    @SerializedName("tier") val tier: Int? = null,
    @SerializedName("icon") private val iconRaw: String? = null,
    /** packs.json 에 같은 기프트가 있으면 그쪽 id. 오버레이가 보유로 칠 때 쓴다. */
    @SerializedName("pack_gift_id") val packGiftId: String? = null
) {
    val nameEn: String get() = nameEnRaw ?: ""
    val icon: String get() = iconRaw ?: "icons/egogift_$id.png"

    /** 아이콘을 불러오는 기존 경로를 그대로 쓰려고 GiftData 모양으로 바꾼다. */
    fun asGiftData(): GiftData = GiftData(id = id, name = name, icon = icon)
}
